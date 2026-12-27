package lol.jobb.shortlink.redirect;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.ObjectWriter;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.domain.ShortLink;
import lol.jobb.shortlink.mapper.ShortLinkMapper;
import lol.jobb.shortlink.mapper.RedirectMapper;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class RedirectCache {
    private static final String GENERATION = "shortlink:bloom:generation:v4";
    private static final String PREFIX = "shortlink:redirect:";
    // 保持原来的 60 秒固定窗口。限流必须在合并回源前逐请求执行。
    private static final DefaultRedisScript<String> LOOKUP = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('EXPIRE', KEYS[1], 60) end
            if n > 300 then return 'LIMIT' end
            return redis.call('GET', KEYS[2])
            """, String.class);
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(RedirectCache.class);
    private final ConcurrentHashMap<String, FutureTask<ShortLink>> loads = new ConcurrentHashMap<>();
    private final LongAdder hits = new LongAdder();
    private final LongAdder shared = new LongAdder();
    private final LongAdder reads = new LongAdder();
    private final LongAdder throttled = new LongAdder();
    private final LongAdder degraded = new LongAdder();
    private final RedissonClient redisson;
    private final StringRedisTemplate redis;
    private final ShortLinkMapper mapper;
    private final RedirectMapper redirectMapper;
    private final ObjectReader reader;
    private final ObjectWriter writer;
    private volatile String generation;

    // 字段名沿用旧缓存格式，两个版本均可读取。有效状态按访问时刻判断。
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record Mapping(long id, String targetUrl, int status, LocalDateTime expireAt) {
        Mapping(ShortLink link) {
            this(link.getId(), link.getTargetUrl(), link.getStatus(), link.getExpireAt());
        }
    }

    private final AtomicBoolean rebuilding = new AtomicBoolean();

    private final Semaphore fallback = new Semaphore(3);

    private long window = System.nanoTime();
    private int budget = 30;

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        var t = new Thread(r, "cache-invalidation");
        t.setDaemon(true);
        return t;
    });

    public RedirectCache(RedissonClient redisson, StringRedisTemplate redis, ShortLinkMapper mapper,
            RedirectMapper redirectMapper, ObjectMapper json) {
        this.redisson = redisson;
        this.redis = redis;
        this.mapper = mapper;
        this.redirectMapper = redirectMapper;
        this.reader = json.readerFor(ShortLink.class);
        this.writer = json.writerFor(Mapping.class);
    }

    private RBloomFilter<String> bloom(String id) {
        return redisson.getBloomFilter("shortlink:bloom:codes:" + id);
    }

    @Scheduled(initialDelay = 1000, fixedDelay = 30000)
    public void rebuildIfNecessary() {
        if (!rebuilding.compareAndSet(false, true)) {
            return;
        }
        RLock lock = redisson.getLock("shortlink:bloom:maintenance");
        try {
            String current = redis.opsForValue().get(GENERATION);
            if (current != null && bloom(current).isExists()) {
                if (!current.equals(generation) && !redirectMapper.hasPending()) {
                    generation = current;
                }
                return;
            }
            generation = null;
            if (!lock.tryLock(0, TimeUnit.MILLISECONDS)) {
                return;
            }
            current = redis.opsForValue().get(GENERATION);
            if (current != null && bloom(current).isExists()) {
                generation = redirectMapper.hasPending() ? null : current;
                return;
            }
            String next = UUID.randomUUID().toString();
            var filter = bloom(next);
            filter.tryInit(1000000, 0.001);
            long cursor = 0;
            while (true) {
                var rows = redirectMapper.indexPage(cursor);
                if (rows.isEmpty()) {
                    break;
                }
                filter.add(rows.stream().map(row -> row.get("shortCode").toString()).toList());
                cursor = Long.parseLong(rows.get(rows.size() - 1).get("id").toString());
            }
            redis.opsForValue().set(GENERATION, next);
            generation = redirectMapper.hasPending() ? null : next;
        } catch (Exception failure) {
            generation = null;
        } finally {
            try {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            } catch (Exception ignored) {
            }
            rebuilding.set(false);
        }
    }

    // 与短链同事务写入待处理表，防止提交后进程退出或重建锁超时造成永久漏查。
    public void indexAfterCommit(List<String> codes) {
        redirectMapper.enqueueIndex(codes);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                if (!addToIndex(codes)) {
                    LOG.warn("Short code indexing deferred, count={}", codes.size());
                }
            }
        });
    }

    private boolean addToIndex(List<String> codes) {
        RLock lock = redisson.getLock("shortlink:bloom:maintenance");
        try {
            if (lock.tryLock(2, TimeUnit.SECONDS)) {
                String current = redis.opsForValue().get(GENERATION);
                if (current != null && bloom(current).isExists()) {
                    bloom(current).add(codes);
                    return true;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            degraded.increment();
        } finally {
            try {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            } catch (Exception ignored) {
            }
        }
        generation = null;
        return false;
    }

    public ShortLink find(String code, String sourceHash) {
        String key = PREFIX + code;
        try {
            String value = redis.execute(LOOKUP, List.of("shortlink:ratelimit:redirect:" + sourceHash, key));
            if ("LIMIT".equals(value)) {
                throw new Problem(429, "请求过于频繁，请稍后重试");
            }
            if (value != null) {
                ShortLink link = reader.readValue(value);
                hits.increment();
                return link;
            }
        } catch (Problem e) {
            throw e;
        } catch (Exception e) {
            degraded.increment();
            return coalesce(code, new FutureTask<>(() -> database(code)));
        }
        return coalesce(code, new FutureTask<>(() -> load(code, key)));
    }

    private ShortLink coalesce(String code, FutureTask<ShortLink> task) {
        var current = loads.putIfAbsent(code, task);
        try {
            if (current == null) {
                task.run();
                return task.get();
            }
            shared.increment();
            return current.get(300, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Problem(503, "服务繁忙，请稍后重试");
        } catch (TimeoutException e) {
            throttled.increment();
            throw new Problem(503, "服务繁忙，请稍后重试");
        } finally {
            if (current == null) {
                loads.remove(code, task);
            }
        }
    }

    private ShortLink load(String code, String key) {
        RLock lock = redisson.getLock("shortlink:code-lock:" + code);
        boolean locked = false;
        try {
            try {
                String current = generation;
                if (current != null && current.equals(redis.opsForValue().get(GENERATION))) {
                    var filter = bloom(current);
                    if (filter.isExists() && !filter.contains(code)) {
                        return null;
                    }
                }
                locked = lock.tryLock(100, TimeUnit.MILLISECONDS);
                String value = redis.opsForValue().get(key);
                if (value != null) {
                    return reader.readValue(value);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Problem(503, "服务繁忙，请稍后重试");
            } catch (Exception e) {
                degraded.increment();
                release(lock, locked);
                locked = false;
            }

            // 回源只执行一次。Redis 回填或释放锁失败时仍返回本次读取结果。
            ShortLink link = database(code);
            if (locked && link != null) {
                try {
                    if (lock.isHeldByCurrentThread()) {
                        int ttl = "ACTIVE".equals(link.getEffectiveStatus())
                                ? ThreadLocalRandom.current().nextInt(50, 61) : 5;
                        redis.opsForValue().set(key, writer.writeValueAsString(new Mapping(link)),
                                Duration.ofSeconds(ttl));
                    }
                } catch (Exception e) {
                    degraded.increment();
                }
            }
            return link;
        } finally {
            release(lock, locked);
        }
    }

    private void release(RLock lock, boolean locked) {
        if (locked) {
            try {
                lock.unlock();
            } catch (Exception e) {
                degraded.increment();
            }
        }
    }

    private synchronized boolean takeBudget() {
        long now = System.nanoTime();
        if (now - window >= TimeUnit.SECONDS.toNanos(1)) {
            window = now;
            budget = 30;
        }
        return budget-- > 0;
    }

    private ShortLink database(String code) {
        if (!fallback.tryAcquire()) {
            throttled.increment();
            throw new Problem(503, "服务繁忙，请稍后重试");
        }
        try {
            if (!takeBudget()) {
                throttled.increment();
                throw new Problem(503, "服务繁忙，请稍后重试");
            }
            reads.increment();
            return mapper.selectOne(Wrappers.<ShortLink>lambdaQuery()
                    .select(ShortLink::getId, ShortLink::getTargetUrl, ShortLink::getStatus, ShortLink::getExpireAt)
                    .eq(ShortLink::getShortCode, code));
        } finally {
            fallback.release();
        }
    }

    public void invalidateAfterCommit(List<String> codes) {
        if (codes.isEmpty()) {
            return;
        }
        redirectMapper.enqueueEviction(codes);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (String code : codes) {
                    invalidate(code);
                    scheduler.schedule(() -> invalidate(code), 1, TimeUnit.SECONDS);
                }
            }
        });
    }

    private boolean invalidate(String code) {
        RLock lock = redisson.getLock("shortlink:code-lock:" + code);
        try {
            if (!lock.tryLock(200, TimeUnit.MILLISECONDS)) {
                return false;
            }
            redis.delete(PREFIX + code);
            loads.remove(code);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            } catch (Exception ignored) {
            }
        }
    }

    @Scheduled(initialDelay = 10000, fixedDelay = 10000)
    public void retryInvalidations() {
        try {
            var rows = redirectMapper.pending();
            if (rows.isEmpty()) {
                return;
            }
            var codes = rows.stream().filter(RedirectMapper.Pending::index)
                    .map(RedirectMapper.Pending::code).toList();
            boolean indexed = codes.isEmpty() || addToIndex(codes);
            if (indexed) {
                redirectMapper.completeIndex(rows.stream().filter(row -> !row.evict())
                        .map(RedirectMapper.Pending::code).toList());
            }
            for (var row : rows) {
                if (row.evict() && invalidate(row.code()) && (indexed || !row.index())) {
                    redirectMapper.complete(row.code(), row.version());
                }
            }
        } catch (Exception failure) {
            LOG.warn("Cache maintenance deferred ({})", failure.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelay = 60000)
    public void logActivity() {
        long hit = hits.sumThenReset(), joined = shared.sumThenReset(), db = reads.sumThenReset();
        long busy = throttled.sumThenReset(), errors = degraded.sumThenReset();
        if (hit + joined + db + busy + errors > 0) {
            LOG.info("Redirects cacheHits={} joined={} dbReads={} busy={} cacheErrors={}", hit, joined, db, busy, errors);
        }
    }

    @jakarta.annotation.PreDestroy
    public void close() {
        scheduler.shutdown();
    }
}
