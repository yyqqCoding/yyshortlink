package lol.jobb.shortlink.mapper;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.domain.AdminCredential;
import lol.jobb.shortlink.domain.SysUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class AccountMapper {
    private final SysUserMapper users;
    private final AdminCredentialMapper credentials;

    public Map<String, Object> userProfile(long userId) {
        SysUser user = users.selectById(userId);
        if (user == null) {
            throw Problem.missing();
        }
        var profile = new LinkedHashMap<String, Object>();
        profile.put("id", user.getId().toString());
        profile.put("nickname", user.getNickname());
        profile.put("avatarUrl", user.getAvatarUrl());
        profile.put("email", user.getEmail());
        return profile;
    }

    public boolean active(long id) {
        return users.exists(Wrappers.<SysUser>lambdaQuery()
                .eq(SysUser::getId, id)
                .eq(SysUser::getStatus, 1));
    }

    /** 同一账号的写操作串行执行，避免并发突破数量限制。 */
    public void lock(long id) {
        SysUser user = users.selectOne(Wrappers.<SysUser>lambdaQuery()
                .select(SysUser::getId)
                .eq(SysUser::getId, id)
                .eq(SysUser::getStatus, 1)
                .last("FOR UPDATE"));
        if (user == null) {
            throw new Problem(403, "账户不可用");
        }
    }

    public long insertUser(String nickname) {
        SysUser user = new SysUser();
        user.setNickname(nickname);
        user.setLastLoginAt(LocalDateTime.now(ZoneOffset.UTC));
        users.insert(user);
        return user.getId();
    }

    public void insertCredential(long id, String username, String passwordHash) {
        AdminCredential admin = new AdminCredential();
        admin.setSingletonId(1);
        admin.setUserId(id);
        admin.setUsername(username);
        admin.setPasswordHash(passwordHash);
        admin.setSessionVersion(UUID.randomUUID().toString());
        credentials.insert(admin);
    }

    public AdminCredential findAdmin() {
        return credentials.selectById(1);
    }

    public void recordLogin(long id) {
        users.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, id)
                .set(SysUser::getLastLoginAt, LocalDateTime.now(ZoneOffset.UTC)));
    }

    public AdminCredential lockCredential(long userId) {
        return credentials.selectOne(Wrappers.<AdminCredential>lambdaQuery()
                .eq(AdminCredential::getUserId, userId)
                .last("FOR UPDATE"));
    }

    public String sessionVersion(long userId) {
        var admin = credentials.selectOne(Wrappers.<AdminCredential>lambdaQuery()
                .select(AdminCredential::getSessionVersion)
                .eq(AdminCredential::getUserId, userId));
        if (admin == null) {
            throw Problem.missing();
        }
        return admin.getSessionVersion();
    }

    public void rotateSession(long userId) {
        credentials.update(null, Wrappers.<AdminCredential>lambdaUpdate()
                .eq(AdminCredential::getUserId, userId)
                .set(AdminCredential::getSessionVersion, UUID.randomUUID().toString()));
    }

    public void updatePassword(String passwordHash, long userId) {
        credentials.update(null, Wrappers.<AdminCredential>lambdaUpdate()
                .eq(AdminCredential::getUserId, userId)
                .set(AdminCredential::getPasswordHash, passwordHash)
                .set(AdminCredential::getSessionVersion, UUID.randomUUID().toString()));
    }
}
