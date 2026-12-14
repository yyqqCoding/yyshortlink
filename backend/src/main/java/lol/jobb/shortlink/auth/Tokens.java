package lol.jobb.shortlink.auth;
import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import javax.crypto.SecretKey;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import lol.jobb.shortlink.common.Store;
@Service
public class Tokens {
 private final SecretKey key; private final StringRedisTemplate redis;private final Store store;
 public Tokens(@Value("${shortlink.jwt-secret}")String secret,StringRedisTemplate redis,Store store){this.key=Keys.hmacShaKeyFor(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8));this.redis=redis;this.store=store;}
 public String issue(long id){Instant now=Instant.now();return Jwts.builder().subject(""+id).issuer("jobb-shortlink").audience().add("jobb-web").and().issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(604800))).id(UUID.randomUUID().toString()).claim("version",version(id)).signWith(key,Jwts.SIG.HS256).compact();}
 public Actor verify(String value){var c=Jwts.parser().verifyWith(key).requireIssuer("jobb-shortlink").requireAudience("jobb-web").build().parseSignedClaims(value);if(!"HS256".equals(c.getHeader().getAlgorithm()))throw new IllegalArgumentException();var b=c.getPayload();if(b.getId()==null||b.getIssuedAt()==null||b.getExpiration()==null||b.getIssuedAt().toInstant().isAfter(Instant.now().plusSeconds(30))||Duration.between(b.getIssuedAt().toInstant(),b.getExpiration().toInstant()).getSeconds()!=604800)throw new IllegalArgumentException();UUID.fromString(b.getId());long id=Long.parseLong(b.getSubject());if(!Objects.equals(b.get("version",String.class),version(id)))throw new IllegalArgumentException();if(Boolean.TRUE.equals(redis.hasKey("auth:revoked:"+b.getId())))throw new IllegalArgumentException();if(store.count("select count(*) from sys_user where id=? and status=1",id)!=1)throw new IllegalArgumentException();return new Actor(id,"WEB",true,b.getId(),b.getExpiration().toInstant());}
 private String version(long id){return store.one("select session_version from admin_credential where user_id=?",id).get("sessionVersion").toString();}
 public void revokeAll(long id){store.jdbc.update("update admin_credential set session_version=? where user_id=?",UUID.randomUUID().toString(),id);}
 public void revoke(Actor a){long seconds=Math.max(1,Duration.between(Instant.now(),a.expires()).getSeconds()+30);redis.opsForValue().set("auth:revoked:"+a.jti(),"1",Duration.ofSeconds(seconds));}
}
