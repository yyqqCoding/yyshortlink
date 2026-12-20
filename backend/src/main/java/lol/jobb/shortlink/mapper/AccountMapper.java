package lol.jobb.shortlink.mapper;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.domain.AdminCredential;
import lol.jobb.shortlink.domain.SysUser;
import lol.jobb.shortlink.domain.SysUserIdentity;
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
    private final SysUserIdentityMapper identities;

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

    public Long findUserIdByIdentity(String provider, String providerUserId) {
        var identity = identities.selectOne(Wrappers.<SysUserIdentity>lambdaQuery()
                .eq(SysUserIdentity::getProvider, provider)
                .eq(SysUserIdentity::getProviderUserId, providerUserId));
        return identity == null ? null : identity.getUserId();
    }

    public void bindIdentity(long userId, String provider, String providerUserId) {
        var byProvider = identities.selectOne(Wrappers.<SysUserIdentity>lambdaQuery()
                .eq(SysUserIdentity::getProvider, provider)
                .eq(SysUserIdentity::getProviderUserId, providerUserId));
        if (byProvider != null && !Long.valueOf(userId).equals(byProvider.getUserId())) {
            throw new Problem(409, "该 GitHub 账号已绑定其他用户");
        }
        var byUser = identities.selectOne(Wrappers.<SysUserIdentity>lambdaQuery()
                .eq(SysUserIdentity::getUserId, userId));
        if (byUser != null && (!provider.equals(byUser.getProvider())
                || !providerUserId.equals(byUser.getProviderUserId()))) {
            throw new Problem(409, "当前用户已绑定其他第三方账号");
        }
        if (byProvider == null) {
            var identity = new SysUserIdentity();
            identity.setUserId(userId);
            identity.setProvider(provider);
            identity.setProviderUserId(providerUserId);
            identities.insert(identity);
        }
    }

    public Long adminUserId() {
        var admin = findAdmin();
        return admin == null ? null : admin.getUserId();
    }

    public void syncProfile(long userId, String nickname, String avatarUrl, String email) {
        users.update(null, Wrappers.<SysUser>lambdaUpdate()
                .eq(SysUser::getId, userId)
                .set(nickname != null && !nickname.isBlank(), SysUser::getNickname, nickname)
                .set(avatarUrl != null && !avatarUrl.isBlank(), SysUser::getAvatarUrl, avatarUrl)
                .set(email != null && !email.isBlank(), SysUser::getEmail, email));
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
