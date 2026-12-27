package lol.jobb.shortlink.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import lol.jobb.shortlink.analytics.EventParser;
import lol.jobb.shortlink.mapper.AnalyticsIngestMapper;
import lol.jobb.shortlink.service.IAnalyticsIngestService;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.FilterExpressionType;
import org.apache.rocketmq.client.apis.consumer.SimpleConsumer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

@Service
public class AccessConsumer {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(AccessConsumer.class);
    private final LongAdder processed = new LongAdder();
    private final LongAdder rejected = new LongAdder();
    private final LongAccumulator maxLagMillis = new LongAccumulator(Long::max, 0);
    private final String endpoint;
    private final IAnalyticsIngestService ingest;
    private final EventParser parser;
    private final ObjectMapper json;
    private volatile boolean running = true;
    private volatile SimpleConsumer consumer;
    private final AnalyticsIngestMapper ingestMapper;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "analytics-consumer");
        t.setDaemon(true);
        return t;
    });

    public AccessConsumer(@Value("${shortlink.mq-endpoint}") String endpoint, IAnalyticsIngestService ingest,
            EventParser parser, ObjectMapper json, AnalyticsIngestMapper ingestMapper) {
        this.ingestMapper = ingestMapper;
        this.endpoint = endpoint;
        this.ingest = ingest;
        this.parser = parser;
        this.json = json;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        worker.execute(this::loop);
    }

    private void loop() {
        while (running) {
            try {
                if (consumer == null) {
                    consumer = ClientServiceProvider.loadService().newSimpleConsumerBuilder()
                            .setClientConfiguration(ClientConfiguration.newBuilder().setEndpoints(endpoint)
                                    .setRequestTimeout(Duration.ofSeconds(15)).build())
                            .setConsumerGroup("shortlink-analytics-consumer")
                            .setSubscriptionExpressions(Map.of("shortlink-access-event",
                                    new FilterExpression("*", FilterExpressionType.TAG)))
                            .setAwaitDuration(Duration.ofSeconds(5)).build();
                }
                var messages = consumer.receive(32, Duration.ofSeconds(60));
                if (messages.isEmpty()) {
                    continue;
                }
                var parsed = new ArrayList<EventParser.Parsed>();
                for (var m : messages) {
                    try {
                        var b = m.getBody();
                        byte[] data = new byte[b.remaining()];
                        b.get(data);
                        parsed.add(parser.parse(json.readValue(data, AccessEvent.class)));
                    } catch (Exception invalid) {
                        ingestMapper.recordRejected(m.getMessageId().toString());
                        rejected.increment();
                    }
                }
                if (!parsed.isEmpty()) {
                    ingest.ingest(parsed);
                    processed.add(parsed.size());
                    Instant committed = Instant.now();
                    for (var p : parsed) {
                        maxLagMillis.accumulate(Duration.between(p.event().accessTime(), committed).toMillis());
                    }
                }
                // 整批事务成功后才并发确认。未确认的消息允许重投，由 event_id 去重。
                var acknowledgements = messages.stream().map(consumer::ackAsync).toArray(CompletableFuture[]::new);
                CompletableFuture.allOf(acknowledgements).get(15, TimeUnit.SECONDS);
            } catch (Exception failure) {
                if (!running) {
                    return;
                }
                LOG.warn("Analytics consumption paused ({})", failure.getClass().getSimpleName());
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @Scheduled(fixedDelay = 60000)
    public void logActivity() {
        long valid = processed.sumThenReset(), invalid = rejected.sumThenReset();
        long lag = maxLagMillis.getThenReset();
        if (valid + invalid + lag > 0) {
            LOG.info("Analytics processed={} rejected={} maxLagMs={}", valid, invalid, lag);
        }
    }

    @jakarta.annotation.PreDestroy
    public void stop() {
        running = false;
        worker.shutdownNow();
        try {
            if (consumer != null) {
                consumer.close();
            }
        } catch (Exception ignored) {
        }
    }
}
