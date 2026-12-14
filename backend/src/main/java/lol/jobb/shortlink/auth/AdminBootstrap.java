package lol.jobb.shortlink.auth;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
@Configuration public class AdminBootstrap {
 @Bean ApplicationRunner initializeAdmin(Accounts accounts,Environment env){return args->accounts.initialize(env.getProperty("ADMIN_INITIAL_USERNAME","admin"),env.getProperty("ADMIN_INITIAL_PASSWORD"));}
}
