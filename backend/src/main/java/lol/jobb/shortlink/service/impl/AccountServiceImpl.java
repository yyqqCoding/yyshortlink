package lol.jobb.shortlink.service.impl;

import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.common.KeyDigest;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.mapper.AccountMapper;
import lol.jobb.shortlink.service.IAccountService;
import lol.jobb.shortlink.service.IGroupService;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** 管理员账号业务实现。 */
@Service
public class AccountServiceImpl implements IAccountService {
    private final AccountMapper mapper;
    private final IGroupService groups;
    private final StringRedisTemplate redis;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);

    private final String dummy = encoder.encode(UUID.randomUUID().toString());

    public AccountServiceImpl(AccountMapper mapper, IGroupService groups, StringRedisTemplate redis) {
        this.mapper = mapper;
        this.groups = groups;
        this.redis = redis;
    }

    @Override
    public Map<String, Object> currentProfile() {
        return mapper.userProfile(Actor.current().userId());
    }

    @Transactional
    @Override
    public void initialize(String username, String password) {
        if (mapper.findAdmin() != null) {
            return;
        }
        if (username == null || !username.matches("[A-Za-z0-9_.-]{3,64}") || password == null
                || password.length() < 16 || password.length() > 72) {
            throw new IllegalStateException(
                    "Configure ADMIN_INITIAL_USERNAME and ADMIN_INITIAL_PASSWORD (16-72 ASCII characters)");
        }
        long id = mapper.insertUser("管理员");
        groups.createDefault(id);
        mapper.insertCredential(id, username, encoder.encode(password));
    }

    @Override
    public long authenticate(String username, String password, String address) {
        limit("auth:login:global", 120);
        limit("auth:login:" + java.util.HexFormat.of().formatHex(KeyDigest.hash(address)), 10);
        var admin = mapper.findAdmin();
        String candidate = password == null ? "" : password;
        boolean matches = candidate.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72
                && encoder.matches(candidate, admin == null ? dummy : admin.getPasswordHash());
        if (!matches || admin == null || !Objects.equals(username, admin.getUsername())
                || !mapper.active(admin.getUserId())) {
            throw new Problem(401, "账号或密码错误");
        }
        long id = admin.getUserId();
        mapper.recordLogin(id);
        return id;
    }

    private void limit(String key, int max) {
        Long n = redis.execute(new DefaultRedisScript<Long>(
                "local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],300) end; return n",
                Long.class), List.of(key));
        if (n == null) {
            throw new Problem(503, "登录服务暂不可用");
        }
        if (n > max) {
            throw new Problem(429, "尝试次数过多，请5分钟后重试");
        }
    }

    @Transactional
    @Override
    public void changePassword(long user, String current, String next) {
        Problem.require(
                next != null && next.length() >= 16
                        && next.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72,
                "新密码至少16个字符，最多72字节");
        var row = mapper.lockCredential(user);
        if (row == null || current == null || current.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72
                || !encoder.matches(current, row.getPasswordHash())) {
            throw new Problem(400, "当前密码错误");
        }
        mapper.updatePassword(encoder.encode(next), user);
    }
}
