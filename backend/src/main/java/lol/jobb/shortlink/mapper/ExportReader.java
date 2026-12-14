package lol.jobb.shortlink.mapper;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.SQLException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 独立的只读连接池，限制大批量导出占用的数据库连接数。 */
@Component
public class ExportReader {
    private final Store reader;
    private final HikariDataSource pool;

    public ExportReader(DataSource dataSource) throws SQLException {
        var config = new HikariConfig();
        var source = dataSource.unwrap(HikariDataSource.class);
        config.setJdbcUrl(source.getJdbcUrl());
        config.setUsername(source.getUsername());
        config.setPassword(source.getPassword());
        config.setDataSourceProperties(source.getDataSourceProperties());
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(0);
        config.setPoolName("export-reader");
        config.setReadOnly(true);
        config.setInitializationFailTimeout(-1);
        pool = new HikariDataSource(config);
        var jdbc = new JdbcTemplate(pool);
        jdbc.setQueryTimeout(120);
        reader = new Store(jdbc);
    }

    @PreDestroy
    public void close() {
        pool.close();
    }

    private String filter(boolean logs, List<Long> members) {
        return " join short_link l on l.id=s.link_id where l.user_id=? and s.link_id in ("
                + (members.isEmpty() ? "NULL" : Store.slots(members.size())) + ") and "
                + (logs ? "s.access_time >= ? and s.access_time < ?" : "s.stat_date between ? and ?");
    }

    public long pageViews(List<Long> members, List<Object> args) {
        String filter = filter(false, members);
        return reader.count("select coalesce(sum(s.pv),0) from link_stats_daily s" + filter, args.toArray());
    }

    public long visitors(List<Long> members, List<Object> args) {
        String filter = filter(false, members);
        return reader.count("select count(*) from (select s.visitor_id from link_visitor_daily s" + filter
                + " group by s.visitor_id) visitors", args.toArray());
    }

    public List<Map<String, Object>> page(boolean logs, List<Long> members, List<Object> args, Object boundary,
            long cursor) {
        String filter = filter(logs, members);
        var pageArgs = new ArrayList<>(args);
        String seek = "";
        if (boundary != null) {
            seek = logs
                    ? " and (s.access_time<? or (s.access_time=? and s.id<?))"
                    : " and (s.link_id>? or (s.link_id=? and s.stat_date>?))";
            Object key = logs ? boundary : cursor;
            pageArgs.add(key);
            pageArgs.add(key);
            pageArgs.add(logs ? cursor : boundary);
        }
        String sql = logs
                ? "select s.id,s.link_id,l.name,s.access_time,s.browser,s.os,s.device,s.source_domain from "
                        + "link_access_log s"
                : "select s.link_id,l.name,s.stat_date,s.pv,s.uv from link_stats_daily s";
        return reader.rows(sql + filter + seek
                + (logs ? " order by s.access_time desc,s.id desc" : " order by s.link_id,s.stat_date")
                + " limit 1000", pageArgs.toArray());
    }
}
