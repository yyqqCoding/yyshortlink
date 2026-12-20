package lol.jobb.shortlink.common;

import lol.jobb.shortlink.auth.IdentityFilter;
import lol.jobb.shortlink.auth.Tokens;
import lol.jobb.shortlink.service.IKeyService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain security(HttpSecurity h, Tokens tokens, IKeyService keys) throws Exception {
        var repo = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repo.setCookieCustomizer(c -> c.secure(true).sameSite("Lax").path("/"));
        h.securityContext(c -> c.securityContextRepository(new NullSecurityContextRepository()))
                .requestCache(c -> c.disable()).logout(c -> c.disable())
                .csrf(c -> c.csrfTokenRepository(repo)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers("/mcp", "/mcp/**"))
                .authorizeHttpRequests(
                        a -> a.requestMatchers("/api/auth/csrf", "/api/auth/login", "/api/auth/github",
                                "/api/auth/github/**", "/error", "/actuator/health")
                                .permitAll().requestMatchers("/api/**", "/mcp", "/mcp/**").authenticated()
                                .anyRequest().permitAll())
                .exceptionHandling(e -> e.authenticationEntryPoint((r, s, x) -> s.sendError(401))
                        .accessDeniedHandler((r, s, x) -> s.sendError(403)))
                .addFilterBefore(new IdentityFilter(tokens, keys), UsernamePasswordAuthenticationFilter.class);
        return h.build();
    }
}
