package lol.jobb.shortlink.auth;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import lol.jobb.shortlink.common.*;
import lol.jobb.shortlink.group.GroupService;
@Service
public class Accounts {
 private final Store store; private final GroupService groups; private final StringRedisTemplate redis;
 private final BCryptPasswordEncoder encoder=new BCryptPasswordEncoder(12);
 private final String dummy=encoder.encode(UUID.randomUUID().toString());
 public Accounts(Store store,GroupService groups,StringRedisTemplate redis){this.store=store;this.groups=groups;this.redis=redis;}
 @Transactional public void initialize(String username,String password){
  if(store.count("select count(*) from admin_credential")>0)return;
  if(username==null||!username.matches("[A-Za-z0-9_.-]{3,64}")||password==null||password.length()<16||password.length()>72)throw new IllegalStateException("Configure ADMIN_INITIAL_USERNAME and ADMIN_INITIAL_PASSWORD (16-72 ASCII characters)");
  long id=store.insert("insert into sys_user(nickname,last_login_at) values(?,utc_timestamp(3))","管理员");groups.createDefault(id);
  store.jdbc.update("insert into admin_credential(singleton_id,user_id,username,password_hash) values(1,?,?,?)",id,username,encoder.encode(password));
 }
 public long authenticate(String username,String password,String address){
  limit("auth:login:global",120);limit("auth:login:"+java.util.HexFormat.of().formatHex(lol.jobb.shortlink.mcp.KeyService.hash(address)),10);
  var rows=store.jdbc.queryForList("select a.user_id,a.username,a.password_hash,u.status from admin_credential a join sys_user u on u.id=a.user_id where a.singleton_id=1");
  Map<String,Object> row=rows.isEmpty()?Map.of():rows.get(0);
  String candidate=password==null?"":password;
  boolean matches=candidate.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=72&&encoder.matches(candidate,Objects.toString(row.get("password_hash"),dummy));
  if(!matches||!Objects.equals(username,row.get("username"))||!Integer.valueOf(1).equals(row.get("status")))throw new Problem(401,"账号或密码错误");
  long id=((Number)row.get("user_id")).longValue();store.jdbc.update("update sys_user set last_login_at=utc_timestamp(3) where id=?",id);return id;
 }
 private void limit(String key,int max){
  Long n=redis.execute(new DefaultRedisScript<Long>("local n=redis.call('INCR',KEYS[1]); if n==1 then redis.call('EXPIRE',KEYS[1],300) end; return n",Long.class),List.of(key));
  if(n==null)throw new Problem(503,"登录服务暂不可用");if(n>max)throw new Problem(429,"尝试次数过多，请5分钟后重试");
 }
 @Transactional public void changePassword(long user,String current,String next){
  Problem.require(next!=null&&next.length()>=16&&next.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=72,"新密码至少16个字符，最多72字节");
  var row=store.jdbc.queryForMap("select password_hash from admin_credential where user_id=? for update",user);
  if(current==null||current.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72||!encoder.matches(current,row.get("password_hash").toString()))throw new Problem(400,"当前密码错误");
  store.jdbc.update("update admin_credential set password_hash=?,session_version=uuid(),updated_at=utc_timestamp(3) where user_id=?",encoder.encode(next),user);
 }
}

