package lol.jobb.shortlink.mapper;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import lol.jobb.shortlink.domain.ApiKey;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class KeyMapper {
    private final Store store;
    private final AccountMapper accounts;
    private final ApiKeyMapper records;

    public void lock(long userId) {
        accounts.lock(userId);
    }

    public List<Map<String, Object>> findActive(byte[] keyHash) {
        return store.jdbc
                .queryForList("select k.user_id,k.scope from api_key k join sys_user u on u.id=k.user_id where "
                        + "k.key_hash=? and k.status=1 and (k.expire_at is null or k.expire_at>utc_timestamp(3)) and "
                        + "u.status=1", keyHash);
    }

    public long countActive(long user) {
        return store.count("select count(*) from api_key where user_id=? and status=1 and (expire_at is null or "
                + "expire_at>utc_timestamp(3))", user);
    }

    public long insertKey(long user, String name, byte[] hash, String prefix, int scope, LocalDateTime expires) {
        ApiKey key = new ApiKey();
        key.setUserId(user);
        key.setName(name);
        key.setKeyHash(hash);
        key.setKeyPrefix(prefix);
        key.setScope(scope);
        key.setExpireAt(expires);
        records.insert(key);
        return key.getId();
    }

    public List<Map<String, Object>> listKeys(long user, int size, long offset) {
        return store.rows("select id,name,key_prefix,case when scope=1 then 'READ_WRITE' else 'READ_ONLY' end "
                + "permission,case when status=0 then 'REVOKED' when expire_at<=utc_timestamp(3) then "
                + "'EXPIRED' else 'ACTIVE' end effective_status,created_at,expire_at,revoked_at from api_key "
                + "where user_id=? order by id desc limit ? offset ?", user, size, offset);
    }

    public long countKeys(long user) {
        return records.selectCount(Wrappers.<ApiKey>lambdaQuery().eq(ApiKey::getUserId, user));
    }

    public long countOwned(long id, long user) {
        return records.selectCount(Wrappers.<ApiKey>lambdaQuery()
                .eq(ApiKey::getId, id)
                .eq(ApiKey::getUserId, user));
    }

    public int revoke(long id, long user) {
        return records.update(null, Wrappers.<ApiKey>lambdaUpdate()
                .eq(ApiKey::getId, id)
                .eq(ApiKey::getUserId, user)
                .set(ApiKey::getStatus, 0)
                .setSql("revoked_at=coalesce(revoked_at,utc_timestamp(3))"));
    }
}
