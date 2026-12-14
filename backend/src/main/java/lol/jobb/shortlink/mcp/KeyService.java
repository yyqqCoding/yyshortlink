package lol.jobb.shortlink.mcp;
import java.util.*;
import java.security.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.common.*;
@Service
public class KeyService {
 private final Store store;private final StringRedisTemplate redis;private final String origin;
 private final SecureRandom random=new SecureRandom();
 public KeyService(Store store,StringRedisTemplate redis,@Value("${shortlink.domain}")String origin){this.store=store;this.redis=redis;this.origin=origin;}
 public static byte[] hash(String value){try{return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));}catch(Exception e){throw new IllegalStateException(e);}}
 public Actor authenticate(HttpServletRequest request){String o=request.getHeader("Origin");if(o!=null&&!o.equals(origin))throw new Problem(403,"Origin不受信任");String value=request.getHeader("Authorization");if(value==null||!value.matches("Bearer jobb_[A-Za-z0-9_-]{43}"))throw new Problem(401,"API Key无效");var found=store.jdbc.queryForList("select k.user_id,k.scope from api_key k join sys_user u on u.id=k.user_id where k.key_hash=? and k.status=1 and (k.expire_at is null or k.expire_at>utc_timestamp(3)) and u.status=1",hash(value.substring(7)));if(found.isEmpty())throw new Problem(401,"API Key无效");long user=((Number)found.get(0).get("user_id")).longValue();limit("mcp:ip:"+HexFormat.of().formatHex(hash(request.getRemoteAddr())),60,1);limit("mcp:user:"+user,120,1);return new Actor(user,"MCP",((Number)found.get(0).get("scope")).intValue()==1,null,null);}
 public void limit(String name,int max,int cost){var script=new DefaultRedisScript<Long>("local n=redis.call('INCRBY',KEYS[1],ARGV[1]); if n==tonumber(ARGV[1]) then redis.call('EXPIRE',KEYS[1],60) end; return n",Long.class);Long n=redis.execute(script,List.of("shortlink:ratelimit:"+name),""+cost);if(n==null)throw new Problem(503,"限流服务暂不可用");if(n>max)throw new Problem(429,"请求过于频繁，请稍后重试");}
 @Transactional public Object create(String name,String permission,String expires){var a=Actor.current();a.write();store.lock(a.userId());Problem.require(name!=null&&!name.isBlank()&&name.strip().length()<=100,"Key名称需为1至100字符");Problem.require(Set.of("READ_ONLY","READ_WRITE").contains(permission),"权限无效");LocalDateTime end=null;if(expires!=null&&!expires.isBlank()){end=LocalDateTime.ofInstant(Instant.parse(expires),ZoneOffset.UTC);Problem.require(end.isAfter(LocalDateTime.now(ZoneOffset.UTC)),"过期时间必须在未来");}if(store.count("select count(*) from api_key where user_id=? and status=1 and (expire_at is null or expire_at>utc_timestamp(3))",a.userId())>=20)throw new Problem(409,"最多20个有效Key");byte[] b=new byte[32];random.nextBytes(b);String value="jobb_"+Base64.getUrlEncoder().withoutPadding().encodeToString(b);long id=store.insert("insert into api_key(user_id,name,key_hash,key_prefix,scope,expire_at) values(?,?,?,?,?,?)",a.userId(),name.strip(),hash(value),value.substring(0,13),permission.equals("READ_WRITE")?1:0,end);return Map.of("id",""+id,"key",value,"name",name.strip(),"permission",permission);}
 public Object list(int page,int size){Problem.require(page>=1&&size>=1&&size<=100,"分页参数无效");long user=Actor.current().userId();return Map.of("records",store.rows("select id,name,key_prefix,case when scope=1 then 'READ_WRITE' else 'READ_ONLY' end permission,case when status=0 then 'REVOKED' when expire_at<=utc_timestamp(3) then 'EXPIRED' else 'ACTIVE' end effective_status,created_at,expire_at,revoked_at from api_key where user_id=? order by id desc limit ? offset ?",user,size,(page-1L)*size),"total",store.count("select count(*) from api_key where user_id=?",user));}
 @Transactional public void revoke(long id){var a=Actor.current();a.write();if(store.count("select count(*) from api_key where id=? and user_id=?",id,a.userId())==0)throw Problem.missing();store.jdbc.update("update api_key set status=0,revoked_at=coalesce(revoked_at,utc_timestamp(3)) where id=? and user_id=?",id,a.userId());}
}
