package lol.jobb.shortlink.auth;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import javax.crypto.SecretKey;
import lol.jobb.shortlink.mapper.AccountMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Objects;
import java.util.UUID;

@Service
public class Tokens {
    private final SecretKey key;
    private final StringRedisTemplate redis;
    private final AccountMapper accounts;

    public Tokens(@Value("${shortlink.jwt-secret}") String secret, StringRedisTemplate redis, AccountMapper accounts) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        this.redis = redis;
        this.accounts = accounts;
    }

    public String issue(long id) {
        Instant now = Instant.now();
        return Jwts.builder().subject("" + id).issuer("jobb-shortlink").audience().add("jobb-web").and()
                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(604800)))
                .id(UUID.randomUUID().toString()).claim("version", version(id)).signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    public Actor verify(String value) {
        var c = Jwts.parser().verifyWith(key).requireIssuer("jobb-shortlink").requireAudience("jobb-web").build()
                .parseSignedClaims(value);
        if (!"HS256".equals(c.getHeader().getAlgorithm())) {
            throw new IllegalArgumentException();
        }
        var b = c.getPayload();
        if (b.getId() == null || b.getIssuedAt() == null || b.getExpiration() == null
                || b.getIssuedAt().toInstant().isAfter(Instant.now().plusSeconds(30))
                || Duration.between(b.getIssuedAt().toInstant(), b.getExpiration().toInstant())
                        .getSeconds() != 604800) {
            throw new IllegalArgumentException();
        }
        UUID.fromString(b.getId());
        long id = Long.parseLong(b.getSubject());
        if (!Objects.equals(b.get("version", String.class), version(id))) {
            throw new IllegalArgumentException();
        }
        if (Boolean.TRUE.equals(redis.hasKey("auth:revoked:" + b.getId()))) {
            throw new IllegalArgumentException();
        }
        if (!accounts.active(id)) {
            throw new IllegalArgumentException();
        }
        return new Actor(id, "WEB", true, b.getId(), b.getExpiration().toInstant());
    }

    private String version(long id) {
        return accounts.sessionVersion(id);
    }

    public void revokeAll(long id) {
        accounts.rotateSession(id);
    }

    public void revoke(Actor a) {
        long seconds = Math.max(1, Duration.between(Instant.now(), a.expires()).getSeconds() + 30);
        redis.opsForValue().set("auth:revoked:" + a.jti(), "1", Duration.ofSeconds(seconds));
    }
}
