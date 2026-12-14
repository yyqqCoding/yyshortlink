package lol.jobb.shortlink.service.impl;

import jakarta.servlet.http.HttpServletRequest;
import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.common.KeyDigest;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.mapper.KeyMapper;
import lol.jobb.shortlink.service.IKeyService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** API 密钥与访问配额业务实现。 */
@Service
public class KeyServiceImpl implements IKeyService {
    private final KeyMapper mapper;
    private final StringRedisTemplate redis;
    private final String origin;

    private final SecureRandom random = new SecureRandom();

    public KeyServiceImpl(KeyMapper mapper, StringRedisTemplate redis,
            @Value("${shortlink.domain}") String origin) {
        this.mapper = mapper;
        this.redis = redis;
        this.origin = origin;
    }

    @Override
    public Actor authenticate(HttpServletRequest request) {
        String o = request.getHeader("Origin");
        if (o != null && !o.equals(origin)) {
            throw new Problem(403, "Origin不受信任");
        }
        String value = request.getHeader("Authorization");
        if (value == null || !value.matches("Bearer jobb_[A-Za-z0-9_-]{43}")) {
            throw new Problem(401, "API Key无效");
        }
        var found = mapper.findActive(KeyDigest.hash(value.substring(7)));
        if (found.isEmpty()) {
            throw new Problem(401, "API Key无效");
        }
        long user = ((Number) found.get(0).get("user_id")).longValue();
        limit("mcp:ip:" + HexFormat.of().formatHex(KeyDigest.hash(request.getRemoteAddr())), 60, 1);
        limit("mcp:user:" + user, 120, 1);
        return new Actor(user, "MCP", ((Number) found.get(0).get("scope")).intValue() == 1, null, null);
    }

    @Override
    public void limit(String name, int max, int cost) {
        var script = new DefaultRedisScript<Long>(
                "local n=redis.call('INCRBY',KEYS[1],ARGV[1]); if n==tonumber(ARGV[1]) then "
                        + "redis.call('EXPIRE',KEYS[1],60) end; return n",
                Long.class);
        Long n = redis.execute(script, List.of("shortlink:ratelimit:" + name), "" + cost);
        if (n == null) {
            throw new Problem(503, "限流服务暂不可用");
        }
        if (n > max) {
            throw new Problem(429, "请求过于频繁，请稍后重试");
        }
    }

    @Transactional
    @Override
    public Object create(String name, String permission, String expires) {
        var a = Actor.current();
        a.write();
        mapper.lock(a.userId());
        Problem.require(name != null && !name.isBlank() && name.strip().length() <= 100, "Key名称需为1至100字符");
        Problem.require(Set.of("READ_ONLY", "READ_WRITE").contains(permission), "权限无效");
        LocalDateTime end = null;
        if (expires != null && !expires.isBlank()) {
            end = LocalDateTime.ofInstant(Instant.parse(expires), ZoneOffset.UTC);
            Problem.require(end.isAfter(LocalDateTime.now(ZoneOffset.UTC)), "过期时间必须在未来");
        }
        if (mapper.countActive(a.userId()) >= 20) {
            throw new Problem(409, "最多20个有效Key");
        }
        byte[] b = new byte[32];
        random.nextBytes(b);
        String value = "jobb_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        long id = mapper.insertKey(a.userId(), name.strip(), KeyDigest.hash(value), value.substring(0, 13),
                permission.equals("READ_WRITE") ? 1 : 0, end);
        return Map.of("id", "" + id, "key", value, "name", name.strip(), "permission", permission);
    }

    @Override
    public Object list(int page, int size) {
        Problem.require(page >= 1 && size >= 1 && size <= 100, "分页参数无效");
        long user = Actor.current().userId();
        return Map.of("records", mapper.listKeys(user, size, (page - 1L) * size), "total", mapper.countKeys(user));
    }

    @Transactional
    @Override
    public void revoke(long id) {
        var a = Actor.current();
        a.write();
        if (mapper.countOwned(id, a.userId()) == 0) {
            throw Problem.missing();
        }
        mapper.revoke(id, a.userId());
    }
}
