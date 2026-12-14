package lol.jobb.shortlink.analytics;
import java.util.*;
import java.time.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.apache.rocketmq.client.apis.*;
import org.apache.rocketmq.client.apis.consumer.*;
import org.apache.rocketmq.client.apis.message.MessageView;
import com.fasterxml.jackson.databind.ObjectMapper;
@Service
public class AccessConsumer {
 private final String endpoint;private final AnalyticsIngest ingest;private final EventParser parser;private final ObjectMapper json;private volatile boolean running=true;private volatile SimpleConsumer consumer;
 private final lol.jobb.shortlink.common.Store store; private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"analytics-consumer");t.setDaemon(true);return t;});
 public AccessConsumer(@Value("${shortlink.mq-endpoint}")String endpoint,AnalyticsIngest ingest,EventParser parser,ObjectMapper json,lol.jobb.shortlink.common.Store store){this.store=store;this.endpoint=endpoint;this.ingest=ingest;this.parser=parser;this.json=json;}
 @EventListener(ApplicationReadyEvent.class) public void start(){worker.execute(this::loop);}
 private void loop(){while(running){try{if(consumer==null)consumer=ClientServiceProvider.loadService().newSimpleConsumerBuilder().setClientConfiguration(ClientConfiguration.newBuilder().setEndpoints(endpoint).setRequestTimeout(Duration.ofSeconds(15)).build()).setConsumerGroup("shortlink-analytics-consumer").setSubscriptionExpressions(Map.of("shortlink-access-event",new FilterExpression("*",FilterExpressionType.TAG))).setAwaitDuration(Duration.ofSeconds(5)).build();List<MessageView> messages=new ArrayList<>();messages.addAll(consumer.receive(32,Duration.ofSeconds(60)));if(messages.isEmpty())continue;var parsed=new ArrayList<EventParser.Parsed>();var valid=new ArrayList<MessageView>();for(var m:messages){try{var b=m.getBody();byte[] data=new byte[b.remaining()];b.get(data);parsed.add(parser.parse(json.readValue(data,AccessEvent.class)));valid.add(m);}catch(Exception invalid){store.jdbc.update("insert ignore into analytics_rejected_event(message_id,reason) values(?,?)",m.getMessageId().toString(),"INVALID_OR_EXPIRED");consumer.ack(m);}}if(!parsed.isEmpty()){ingest.ingest(parsed);for(var m:valid)consumer.ack(m);}}catch(Exception failure){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Analytics consumption paused ({})",failure.toString());try{Thread.sleep(5000);}catch(InterruptedException stop){Thread.currentThread().interrupt();return;}}}}
 @jakarta.annotation.PreDestroy public void stop(){running=false;worker.shutdownNow();try{if(consumer!=null)consumer.close();}catch(Exception ignored){}}
}

