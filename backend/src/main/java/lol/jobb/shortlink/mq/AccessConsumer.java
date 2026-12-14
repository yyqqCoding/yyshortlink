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
import org.apache.rocketmq.client.apis.message.MessageView;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class AccessConsumer {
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
                List<MessageView> messages = new ArrayList<>();
                messages.addAll(consumer.receive(32, Duration.ofSeconds(60)));
                if (messages.isEmpty()) {
                    continue;
                }
                var parsed = new ArrayList<EventParser.Parsed>();
                var valid = new ArrayList<MessageView>();
                for (var m : messages) {
                    try {
                        var b = m.getBody();
                        byte[] data = new byte[b.remaining()];
                        b.get(data);
                        parsed.add(parser.parse(json.readValue(data, AccessEvent.class)));
                        valid.add(m);
                    } catch (Exception invalid) {
                        ingestMapper.recordRejected(m.getMessageId().toString());
                        consumer.ack(m);
                    }
                }
                if (!parsed.isEmpty()) {
                    ingest.ingest(parsed);
                    for (var m : valid) {
                        consumer.ack(m);
                    }
                }
            } catch (Exception failure) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Analytics consumption paused ({})",
                        failure.toString());
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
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
