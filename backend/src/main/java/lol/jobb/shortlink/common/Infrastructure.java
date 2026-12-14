package lol.jobb.shortlink.common;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class Infrastructure {

    @Bean(destroyMethod = "shutdown")
    RedissonClient redisson(@Value("${spring.data.redis.host}") String host,
            @Value("${spring.data.redis.port}") int port) {
        var c = new Config();
        c.setThreads(2).setNettyThreads(2);
        c.useSingleServer().setAddress("redis://" + host + ":" + port).setConnectionMinimumIdleSize(1)
                .setConnectionPoolSize(6).setTimeout(800).setRetryAttempts(0);
        return Redisson.create(c);
    }
}
