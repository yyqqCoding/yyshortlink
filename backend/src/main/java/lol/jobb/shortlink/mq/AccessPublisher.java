package lol.jobb.shortlink.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

@Service
public class AccessPublisher {
    private static final Logger LOG = LoggerFactory.getLogger(AccessPublisher.class);
    private static final String TOPIC = "shortlink-access-event";
    private static final int MAX_IN_FLIGHT = 16;
    private final Semaphore slots = new Semaphore(MAX_IN_FLIGHT);
    private final LongAdder dropped = new LongAdder();
    private final LongAdder failed = new LongAdder();
    private final LongAdder sent = new LongAdder();
    private final String endpoint;
    private final ObjectMapper json;
    private volatile Producer producer;
    private ClientServiceProvider provider;

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), r -> {
                Thread t = new Thread(r, "access-publish");
                t.setDaemon(true);
                return t;
            }, (task, pool) -> dropped.increment());

    public AccessPublisher(@Value("${shortlink.mq-endpoint}") String endpoint, ObjectMapper json) {
        this.endpoint = endpoint;
        this.json = json;
    }

    public void publish(AccessEvent event) {
        executor.execute(() -> send(event));
    }

    // 仅后台发送线程等待许可，跳转线程不等待 Broker。重试沿用相同的 eventId。
    private void send(AccessEvent event) {
        try {
            slots.acquire();
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            dropped.increment();
            return;
        }
        try {
            if (producer == null) {
                provider = ClientServiceProvider.loadService();
                producer = provider.newProducerBuilder()
                        .setClientConfiguration(ClientConfiguration.newBuilder().setEndpoints(endpoint)
                                .setRequestTimeout(Duration.ofMillis(800)).build())
                        .setTopics(TOPIC).setMaxAttempts(2).build();
            }
            var message = provider.newMessageBuilder().setTopic(TOPIC).setKeys(event.eventId())
                    .setBody(json.writeValueAsBytes(event)).build();
            producer.sendAsync(message).whenComplete((receipt, error) -> {
                if (error == null) {
                    sent.increment();
                } else {
                    failed.increment();
                }
                slots.release();
            });
        } catch (Exception e) {
            failed.increment();
            slots.release();
        }
    }

    @Scheduled(fixedDelay = 60000)
    public void logActivity() {
        long ok = sent.sumThenReset(), errors = failed.sumThenReset(), lost = dropped.sumThenReset();
        int queued = executor.getQueue().size(), pending = MAX_IN_FLIGHT - slots.availablePermits();
        if (errors + lost > 0) {
            LOG.warn("Access publishing sent={} failed={} dropped={} queued={} inFlight={}",
                    ok, errors, lost, queued, pending);
        } else if (ok + queued + pending > 0) {
            LOG.info("Access publishing sent={} queued={} inFlight={}", ok, queued, pending);
        }
    }

    @jakarta.annotation.PreDestroy
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(4, TimeUnit.SECONDS)) {
                dropped.add(executor.shutdownNow().size());
            }
            if (slots.tryAcquire(MAX_IN_FLIGHT, 3, TimeUnit.SECONDS)) {
                slots.release(MAX_IN_FLIGHT);
            } else {
                LOG.warn("Access publishing still in flight at shutdown");
            }
        } catch (InterruptedException e) {
            dropped.add(executor.shutdownNow().size());
            Thread.currentThread().interrupt();
        } finally {
            try {
                if (producer != null) {
                    producer.close();
                }
            } catch (Exception failure) {
                LOG.warn("Access producer close failed ({})", failure.getClass().getSimpleName());
            }
            logActivity();
        }
    }
}
