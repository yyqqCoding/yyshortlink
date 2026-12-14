package lol.jobb.shortlink.group;
import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.common.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
@Service
public class GroupService {
 private final Store store;public GroupService(Store store){this.store=store;}
 public void createDefault(long user){store.jdbc.update("insert into link_group(user_id,name,is_default,sort_order) values(?,'默认分组',1,0)",user);}
 public long defaultId(long user){return Long.parseLong(store.one("select id from link_group where user_id=? and is_default=1",user).get("id").toString());}
 public void owned(long user,long group){if(store.count("select count(*) from link_group where user_id=? and id=?",user,group)!=1)throw Problem.missing();}
 @Transactional(readOnly=true) public List<Map<String,Object>> list(){return store.rows("select g.id,g.name,g.is_default,g.sort_order,count(l.id) link_count from link_group g left join short_link l on l.group_id=g.id and l.deleted_at is null where g.user_id=? group by g.id order by g.is_default desc,g.sort_order,g.id",Actor.current().userId());}
 @Transactional public Map<String,Object> create(String name){var a=Actor.current();a.write();store.lock(a.userId());name=name(name);if(store.count("select count(*) from link_group where user_id=?",a.userId())>=100)throw new Problem(409,"分组上限为100个");long id=store.insert("insert into link_group(user_id,name,is_default,sort_order) select ?,?,0,coalesce(max(sort_order),0)+1 from link_group where user_id=?",a.userId(),name,a.userId());return detail(id,a.userId());}
 @Transactional public Map<String,Object> rename(long id,String name){var a=Actor.current();a.write();store.lock(a.userId());owned(a.userId(),id);store.jdbc.update("update link_group set name=? where id=?",name(name),id);return detail(id,a.userId());}
 @Transactional public Object delete(long id){var a=Actor.current();a.write();store.lock(a.userId());owned(a.userId(),id);long target=defaultId(a.userId());if(id==target)throw new Problem(409,"默认分组不能删除");int moved=store.jdbc.update("update short_link set group_id=? where user_id=? and group_id=?",target,a.userId(),id);store.jdbc.update("delete from link_group where id=? and user_id=?",id,a.userId());return Map.of("deletedGroupId",""+id,"defaultGroupId",""+target,"movedLinkCount",moved);}
 @Transactional public void reorder(List<Long> ids){var a=Actor.current();a.write();store.lock(a.userId());var current=store.jdbc.queryForList("select id from link_group where user_id=? and is_default=0",Long.class,a.userId());if(ids==null||ids.size()!=current.size()||new HashSet<>(ids).size()!=ids.size()||!new HashSet<>(ids).equals(new HashSet<>(current)))throw new Problem(409,"分组列表已变化，请刷新");for(int i=0;i<ids.size();i++)store.jdbc.update("update link_group set sort_order=? where id=?",i+1,ids.get(i));}
 private Map<String,Object> detail(long id,long user){return store.one("select g.id,g.name,g.is_default,g.sort_order,(select count(*) from short_link where group_id=g.id and deleted_at is null) link_count from link_group g where g.id=? and g.user_id=?",id,user);}
 private String name(String s){Problem.require(s!=null,"请输入分组名称");s=s.strip();Problem.require(!s.isEmpty()&&s.length()<=50&&s.chars().noneMatch(Character::isISOControl),"分组名称需为1至50个有效字符");return s;}
}
