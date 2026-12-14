package lol.jobb.shortlink.mapper;

import lol.jobb.shortlink.analytics.LogCursor;
import lol.jobb.shortlink.domain.dto.AnalyticsScope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class AnalyticsMapper {
    private final Store store;

    private String filter(AnalyticsScope s) {
        return " join short_link l on l.id=s.link_id where l.user_id=? and "
                + (s.type().equals("LINK") ? "l.id=?" : "l.group_id=?") + " and s.stat_date between ? and ?";
    }

    private Object[] args(AnalyticsScope s) {
        return new Object[]{s.user(), s.id(), s.start(), s.end()};
    }

    public boolean ownsScope(String type, long id, long user) {
        String table = type.equals("LINK") ? "short_link" : "link_group";
        return store.count("select count(*) from " + table + " where id=? and user_id=?", id, user) == 1;
    }

    public java.sql.Timestamp firstCreated(String type, long user, long id) {
        return store.jdbc.queryForObject("select min(created_at) from short_link where user_id=? and "
                + (type.equals("LINK") ? "id=?" : "group_id=?"), java.sql.Timestamp.class, user, id);
    }

    public long pageViews(AnalyticsScope s) {
        return store.count("select coalesce(sum(s.pv),0) from link_stats_daily s" + filter(s), args(s));
    }

    public long visitors(AnalyticsScope s) {
        return store.count("select count(distinct s.visitor_id) from link_visitor_daily s" + filter(s), args(s));
    }

    public List<Map<String, Object>> trend(AnalyticsScope s, String g) {
        String bucket = g.equals("HOUR")
                ? "lpad(s.stat_hour,2,'0')"
                : g.equals("MONTH") ? "date_format(s.stat_date,'%Y-%m')" : "date_format(s.stat_date,'%Y-%m-%d')";
        String table = g.equals("HOUR") ? "link_stats_hourly" : "link_stats_daily";
        return store.rows("select " + bucket + " bucket,sum(s.pv) pv from " + table + " s" + filter(s)
                + " group by bucket order by bucket", args(s));
    }

    public List<Map<String, Object>> distribution(AnalyticsScope s, String dimension, int top) {
        String sql;
        if (dimension.equals("HOUR")) {
            sql = "select s.stat_hour value,sum(s.pv) pv from link_stats_hourly s" + filter(s)
                    + " group by value order by pv desc,value limit " + (top + 1);
        } else if (dimension.equals("WEEKDAY")) {
            sql = "select weekday(s.stat_date)+1 value,sum(s.pv) pv from link_stats_daily s" + filter(s)
                    + " group by value order by pv desc,value limit " + (top + 1);
        } else {
            sql = "select s.dimension_value value,sum(s.pv) pv from link_dimension_stats s" + filter(s)
                    + " and s.dimension_type='" + dimension + "' group by value order by pv desc,value limit "
                    + (top + 1);
        }
        return store.rows(sql, args(s));
    }

    public List<Map<String, Object>> logs(AnalyticsScope s, LogCursor.Position position, int size) {
        var args = new ArrayList<Object>(Arrays.asList(args(s)));
        String filter = filter(s);
        if (position != null) {
            filter += " and (s.access_time<? or (s.access_time=? and s.id<?))";
            var time = java.sql.Timestamp.from(position.time());
            args.add(time);
            args.add(time);
            args.add(position.id());
        }
        return store
                .rows("select s.id,s.link_id,l.name,s.access_time,s.browser,s.os,s.device,s.source_domain from "
                        + "link_access_log s" + filter + " order by s.access_time desc,s.id desc limit "
                        + (size + 1), args.toArray());
    }

    public record VisitorCounts(long total, long fresh) {
    }

    public VisitorCounts countVisitors(AnalyticsScope s) {
        String membership = " join short_link l on l.id=v.link_id where l.user_id=? and "
                + (s.type().equals("LINK") ? "l.id=?" : "l.group_id=?");
        long total = store.count(
                "select count(*) from (select v.visitor_id from link_visitor_daily v" + membership
                        + " and v.stat_date between ? and ? group by v.visitor_id) t",
                s.user(), s.id(), s.start(), s.end());
        long fresh = store.count(
                "select count(*) from (select v.visitor_id from link_visitor_daily v" + membership
                        + " and v.stat_date<=? group by v.visitor_id having min(v.stat_date)>=?) t",
                s.user(), s.id(), s.end(), s.start());
        return new VisitorCounts(total, fresh);
    }

    public List<Long> members(AnalyticsScope s) {
        return store.jdbc.queryForList(
                "select id from short_link where user_id=? and "
                        + (s.type().equals("LINK") ? "id=?" : "group_id=?") + " order by id",
                Long.class, s.user(), s.id());
    }

    public Object linkName(long id, long user) {
        return store.one("select name from short_link where id=? and user_id=?", id, user).get("name");
    }
}
