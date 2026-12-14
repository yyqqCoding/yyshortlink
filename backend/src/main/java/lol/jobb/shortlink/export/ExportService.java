package lol.jobb.shortlink.export;
import java.util.*;
import java.nio.file.*;
import java.time.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.alibaba.excel.EasyExcel;
import lol.jobb.shortlink.analytics.AnalyticsQuery;
import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.common.*;
@Service
public class ExportService {
 private final com.zaxxer.hikari.HikariDataSource pool;
 private final Store reader;
 private final Store store;private final AnalyticsQuery query;private final Path root;private final ObjectMapper json;private final TransactionTemplate tx;
 private final ThreadPoolExecutor executor=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(20),r->new Thread(r,"xlsx-export"),new ThreadPoolExecutor.AbortPolicy());
 public ExportService(Store store,AnalyticsQuery query,@Value("${shortlink.export-dir}")String dir,ObjectMapper json,PlatformTransactionManager manager)throws Exception{var config=new com.zaxxer.hikari.HikariConfig();
 var source=store.jdbc.getDataSource().unwrap(com.zaxxer.hikari.HikariDataSource.class);
 config.setJdbcUrl(source.getJdbcUrl());
 config.setUsername(source.getUsername());
 config.setPassword(source.getPassword());
 config.setDataSourceProperties(source.getDataSourceProperties());
 config.setMaximumPoolSize(1);
 config.setMinimumIdle(0);
 config.setPoolName("export-reader");
 config.setReadOnly(true);
 config.setInitializationFailTimeout(-1);
 pool=new com.zaxxer.hikari.HikariDataSource(config);
 var jdbc=new org.springframework.jdbc.core.JdbcTemplate(pool);
 jdbc.setQueryTimeout(120);
 reader=new Store(jdbc);
 this.store=store;this.query=query;this.root=Path.of(dir).toAbsolutePath().normalize();this.json=json;this.tx=new TransactionTemplate(manager);Files.createDirectories(root);store.jdbc.update("update export_task set status='FAILED',error_message='服务重启，请重新提交',finished_at=utc_timestamp(3) where status in ('PENDING','RUNNING')");try(var files=Files.list(root)){files.filter(p->p.getFileName().toString().endsWith(".part")).forEach(p->{try{Files.deleteIfExists(p);}catch(Exception ignored){}});}}
 public Object create(Map<String,?> params){var actor=Actor.current();actor.write();String type=Objects.toString(params.get("exportType"),"STATISTICS");Problem.require(Set.of("ACCESS_LOGS","STATISTICS").contains(type),"导出类型无效");var scope=query.scope(params);var members=query.members(scope);Problem.require(members.size()<=10000,"导出范围过大，请选择更小分组");long id=Objects.requireNonNull(tx.execute(t->{store.lock(actor.userId());if(store.count("select count(*) from export_task where user_id=? and status in ('PENDING','RUNNING')",actor.userId())>0)throw new Problem(409,"已有导出任务正在运行");try{return store.insert("insert into export_task(user_id,export_type,query_params) values(?,?,?)",actor.userId(),type,json.writeValueAsString(Map.of("scopeType",scope.type(),"scopeId",""+scope.id(),"linkIds",members.stream().map(Object::toString).toList(),"startDate",scope.start().toString(),"endDate",scope.end().toString())));}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException(e);}}));try{executor.execute(()->run(id,scope,members,type));}catch(RejectedExecutionException full){fail(id,"导出队列已满，请稍后重试");throw new Problem(503,"导出队列已满，任务已标记失败");}return Map.of("taskId",""+id,"status","PENDING","exportedRows",0);}
 private void run(long id,AnalyticsQuery.Scope scope,List<Long> members,String type){if(store.jdbc.update("update export_task set status='RUNNING',started_at=utc_timestamp(3) where id=? and status='PENDING'",id)!=1)return;Path temp=root.resolve(id+".part"),file=root.resolve(id+".xlsx");long total=0;try{
  List<String> columns=type.equals("ACCESS_LOGS")?List.of("id","linkId","name","accessTime","browser","os","device","sourceDomain"):List.of("linkId","name","statDate","pv","uv");
  try(var writer=EasyExcel.write(temp.toFile()).excelType(com.alibaba.excel.support.ExcelTypeEnum.XLSX).head(columns.stream().map(List::of).toList()).build()){
   boolean logs=type.equals("ACCESS_LOGS");
   var args=new ArrayList<Object>();
   args.add(scope.user());args.addAll(members);args.add(scope.start());args.add(scope.end());
   String filter=" join short_link l on l.id=s.link_id where l.user_id=? and s.link_id in ("+
       (members.isEmpty()?"NULL":Store.slots(members.size()))+") and "+(logs?"s.access_time >= ? and s.access_time < ?":"s.stat_date between ? and ?");
   if(logs){args.set(args.size()-2,java.sql.Timestamp.from(scope.start().atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant()));args.set(args.size()-1,java.sql.Timestamp.from(scope.end().plusDays(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant()));}
   if(!logs){
    long pv=reader.count("select coalesce(sum(s.pv),0) from link_stats_daily s"+filter,args.toArray());
     long uv=reader.count("select count(*) from (select s.visitor_id from link_visitor_daily s"+filter+" group by s.visitor_id) visitors",args.toArray());
    var summary=EasyExcel.writerSheet(0,"汇总").head(List.of(List.of("指标"),List.of("值"))).build();
    writer.write(List.of(List.of("范围",scope.type()+" "+scope.id()),List.of("开始日期",scope.start().toString()),
      List.of("结束日期",scope.end().toString()),List.of("时区","Asia/Shanghai"),List.of("链接数",members.size()),
      List.of("PV",pv),List.of("去重 UV",uv)),summary);
   }
   int sheetNo=logs?0:1,sheetRows=0;
   var sheet=EasyExcel.writerSheet(sheetNo,"数据1").build();
   writer.write(Collections.emptyList(),sheet);
   long cursor=0;
   Object boundary=null;
   while(true){
    if(Thread.currentThread().isInterrupted())throw new InterruptedException();
    var pageArgs=new ArrayList<>(args);
    String seek="";
    if(boundary!=null){
     seek=logs?" and (s.access_time<? or (s.access_time=? and s.id<?))":
               " and (s.link_id>? or (s.link_id=? and s.stat_date>?))";
     Object key=logs?boundary:cursor;
     pageArgs.add(key);pageArgs.add(key);pageArgs.add(logs?cursor:boundary);
    }
    String sql=logs?"select s.id,s.link_id,l.name,s.access_time,s.browser,s.os,s.device,s.source_domain from link_access_log s":
      "select s.link_id,l.name,s.stat_date,s.pv,s.uv from link_stats_daily s";
    var rows=reader.rows(sql+filter+seek+(logs?" order by s.access_time desc,s.id desc":" order by s.link_id,s.stat_date")+" limit 1000",pageArgs.toArray());
    if(!rows.isEmpty()){
     var last=rows.get(rows.size()-1);
     cursor=Long.parseLong(last.get(logs?"id":"linkId").toString());
     boundary=logs?last.get("accessTime"):last.get("statDate");
    }
    if(rows.isEmpty())break;if(sheetRows+rows.size()>1000000){sheet=EasyExcel.writerSheet(++sheetNo,"数据"+(sheetNo+(logs?1:0))).build();sheetRows=0;}var data=new ArrayList<List<Object>>();for(var row:rows){var line=new ArrayList<Object>();for(String c:columns){Object value=row.get(c);String text=value==null?"":value.toString();if(!text.isEmpty()&&"=+-@".indexOf(text.charAt(0))>=0)text="'"+text;line.add(value instanceof Number?value:text);}data.add(line);}writer.write(data,sheet);total+=rows.size();sheetRows+=rows.size();store.jdbc.update("update export_task set exported_rows=? where id=?",total,id);if(Files.size(temp)>512L*1024*1024)throw new IllegalStateException("文件超过512MB限制");
   }
  }
  if(Files.size(temp)>512L*1024*1024)throw new IllegalStateException("文件超过512MB限制");Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING);store.jdbc.update("update export_task set status='SUCCESS',file_path=?,file_size=?,exported_rows=?,finished_at=utc_timestamp(3),expire_at=utc_timestamp(3)+interval 24 hour where id=?",file.getFileName().toString(),Files.size(file),total,id);
 }catch(Exception e){try{Files.deleteIfExists(file);Files.deleteIfExists(temp);}catch(Exception ignored){}fail(id,"导出失败，请缩小范围后重试");}}
 private void fail(long id,String message){store.jdbc.update("update export_task set status='FAILED',error_message=?,finished_at=utc_timestamp(3) where id=?",message,id);}
 public Object list(int page,int size){Problem.require(page>=1&&size>=1&&size<=100,"分页参数无效");long user=Actor.current().userId();return Map.of("records",store.rows("select id,export_type,case when status='SUCCESS' and expire_at<=utc_timestamp(3) then 'EXPIRED' else status end as status,exported_rows,file_size,error_message,created_at,finished_at,expire_at from export_task where user_id=? order by id desc limit ? offset ?",user,size,(page-1L)*size),"total",store.count("select count(*) from export_task where user_id=?",user));}
 public Map<String,Object> status(long id){var row=store.one("select id,export_type,case when status='SUCCESS' and expire_at<=utc_timestamp(3) then 'EXPIRED' else status end as status,exported_rows,file_size,error_message,created_at,finished_at,expire_at from export_task where id=? and user_id=?",id,Actor.current().userId());if("SUCCESS".equals(row.get("status")))row.put("downloadUrl","/api/exports/"+id+"/download");return row;}
 public Path download(long id){var row=store.one("select status,file_path,expire_at>utc_timestamp(3) valid from export_task where id=? and user_id=?",id,Actor.current().userId());if(!"SUCCESS".equals(row.get("status"))||!Boolean.TRUE.equals(row.get("valid"))&& !Integer.valueOf(1).equals(row.get("valid"))&&!Long.valueOf(1).equals(row.get("valid")))throw new Problem(410,"文件未完成或已过期");Path path=root.resolve(Objects.toString(row.get("filePath"))).normalize();if(!path.startsWith(root)||!Files.isRegularFile(path))throw Problem.missing();return path;}
 @Scheduled(fixedDelay=300000) public void cleanup(){var rows=store.rows("select id,file_path from export_task where status='SUCCESS' and expire_at<=utc_timestamp(3)");for(var row:rows){try{Path p=root.resolve(row.get("filePath").toString()).normalize();if(p.startsWith(root))Files.deleteIfExists(p);store.jdbc.update("update export_task set status='EXPIRED' where id=?",row.get("id"));}catch(Exception ignored){}}}
 @jakarta.annotation.PreDestroy public void stop()throws InterruptedException{executor.shutdown();if(!executor.awaitTermination(20,TimeUnit.SECONDS))executor.shutdownNow();pool.close();}
}
