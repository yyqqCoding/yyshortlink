package lol.jobb.shortlink.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Service
public class AccessPublisher {
    private final String endpoint;
    private final ObjectMapper json;
    private volatile Producer producer;

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), r -> {
                Thread t = new Thread(r, "access-publish");
                t.setDaemon(true);
                return t;
            }, (task, pool) -> {
                ((AccessPublisher.PublishTask) task).rejected();
            });

    private final java.util.concurrent.atomic.LongAdder failures = new java.util.concurrent.atomic.LongAdder();

    public AccessPublisher(@Value("${shortlink.mq-endpoint}") String endpoint, ObjectMapper json) {
        this.endpoint = endpoint;
        this.json = json;
    }

    private final class PublishTask implements Runnable {
        private final AccessEvent event;
        PublishTask(AccessEvent event) {
            this.event = event;
        }
        public void run() {
            send(event);
        }
        void rejected() {
            failures.increment();
        }
    }

    public void publish(AccessEvent event) {
        executor.execute(new PublishTask(event));
    }

    private void send(AccessEvent event) {
        try {
            var provider = ClientServiceProvider.loadService();
            if (producer == null) {
                producer = provider.newProducerBuilder()
                        .setClientConfiguration(ClientConfiguration.newBuilder().setEndpoints(endpoint)
                                .setRequestTimeout(Duration.ofMillis(800)).build())
                        .setTopics("shortlink-access-event").setMaxAttempts(1).build();
            }
            var message = provider.newMessageBuilder().setTopic("shortlink-access-event").setKeys(event.eventId())
                    .setBody(json.writeValueAsBytes(event)).build();
            producer.send(message);
        } catch (Exception e) {
            failures.increment();
        }
    }

    @jakarta.annotation.PreDestroy
    public void close() {
        executor.shutdownNow();
        try {
            if (producer != null) {
                producer.close();
            }
        } catch (Exception ignored) {
        }
    }
}
