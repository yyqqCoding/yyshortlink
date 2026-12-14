package lol.jobb.shortlink.redirect;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.domain.ShortLink;
import lol.jobb.shortlink.mapper.ShortLinkMapper;
import lol.jobb.shortlink.mapper.RedirectMapper;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class RedirectCache {
    private static final String GENERATION = "shortlink:bloom:generation:v4";
    private final RedissonClient redisson;
    private final StringRedisTemplate redis;
    private final ShortLinkMapper mapper;
    private final RedirectMapper redirectMapper;
    private final ObjectMapper json;
    private volatile String generation;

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
        this.json = json;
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
                generation = current;
                return;
            }
            generation = null;
            if (!lock.tryLock(0, TimeUnit.MILLISECONDS)) {
                return;
            }
            current = redis.opsForValue().get(GENERATION);
            if (current != null && bloom(current).isExists()) {
                generation = current;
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
                for (var row : rows) {
                    filter.add(row.get("shortCode").toString());
                    cursor = Long.parseLong(row.get("id").toString());
                }
            }
            redis.opsForValue().set(GENERATION, next);
            generation = next;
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

    public void add(String code) {
        RLock lock = redisson.getLock("shortlink:bloom:maintenance");
        try {
            if (!lock.tryLock(2, TimeUnit.SECONDS)) {
                generation = null;
                return;
            }
            String current = redis.opsForValue().get(GENERATION);
            if (current != null && bloom(current).isExists()) {
                bloom(current).add(code);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            generation = null;
        } catch (Exception e) {
            generation = null;
            throw new Problem(503, "短码索引暂不可用");
        } finally {
            try {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            } catch (Exception ignored) {
            }
        }
    }

    public ShortLink find(String code) {
        try {
            String value = redis.opsForValue().get("shortlink:redirect:" + code);
            if (value != null) {
                return json.readValue(value, ShortLink.class);
            }
            String current = generation;
            if (current != null && current.equals(redis.opsForValue().get(GENERATION)) && bloom(current).isExists()
                    && !bloom(current).contains(code)) {
                return null;
            }
            RLock lock = redisson.getLock("shortlink:code-lock:" + code);
            if (!lock.tryLock(100, TimeUnit.MILLISECONDS)) {
                return database(code);
            }
            try {
                value = redis.opsForValue().get("shortlink:redirect:" + code);
                if (value != null) {
                    return json.readValue(value, ShortLink.class);
                }
                ShortLink link = database(code);
                if (link != null && link.getEffectiveStatus().equals("ACTIVE")) {
                    redis.opsForValue().set("shortlink:redirect:" + code, json.writeValueAsString(link),
                            Duration.ofSeconds(60));
                }
                return link;
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        } catch (Problem e) {
            throw e;
        } catch (Exception e) {
            generation = null;
            return database(code);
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
        if (!takeBudget() || !fallback.tryAcquire()) {
            throw new Problem(503, "服务繁忙，请稍后重试");
        }
        try {
            return mapper.selectOne(Wrappers.<ShortLink>lambdaQuery().eq(ShortLink::getShortCode, code));
        } finally {
            fallback.release();
        }
    }

    public void invalidateAfterCommit(String code) {
        redirectMapper.enqueue(code);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                invalidate(code);
                scheduler.schedule(() -> invalidate(code), 1, TimeUnit.SECONDS);
            }
        });
    }

    private boolean invalidate(String code) {
        RLock lock = redisson.getLock("shortlink:code-lock:" + code);
        try {
            if (!lock.tryLock(200, TimeUnit.MILLISECONDS)) {
                return false;
            }
            redis.delete("shortlink:redirect:" + code);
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
            for (var row : redirectMapper.pending()) {
                String code = row.get("shortCode").toString();
                if (invalidate(code)) {
                    redirectMapper.complete(code,
                            java.sql.Timestamp.from(Instant.parse(row.get("updatedAt").toString())));
                }
            }
        } catch (Exception ignored) {
        }
    }

    @jakarta.annotation.PreDestroy
    public void close() {
        scheduler.shutdown();
    }
}
