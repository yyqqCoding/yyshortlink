package lol.jobb.shortlink.auth;

import lol.jobb.shortlink.service.IAccountService;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
public class AdminBootstrap {

    @Bean
    ApplicationRunner initializeAdmin(IAccountService accounts, Environment env) {
        return args -> accounts.initialize(env.getProperty("ADMIN_INITIAL_USERNAME", "admin"),
                env.getProperty("ADMIN_INITIAL_PASSWORD"));
    }
}
