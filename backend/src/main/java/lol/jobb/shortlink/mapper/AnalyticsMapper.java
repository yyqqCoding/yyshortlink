package lol.jobb.shortlink.mapper;

import lol.jobb.shortlink.analytics.LogCursor;
import lol.jobb.shortlink.domain.dto.AnalyticsScope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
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

    public record Totals(long pv, long uv) {
    }

    public Totals totals(AnalyticsScope s) {
        if ("LINK".equals(s.type()) && s.start().equals(s.end())) {
            return store.jdbc.queryForObject(
                    "select coalesce(sum(s.pv),0),coalesce(sum(s.uv),0) from link_stats_daily s" + filter(s),
                    (rs, i) -> new Totals(rs.getLong(1), rs.getLong(2)), args(s));
        }
        return new Totals(pageViews(s), store.count(
                "select count(distinct s.visitor_id) from link_visitor_daily s" + filter(s), args(s)));
    }

    private String bucket(String g) {
        return g.equals("HOUR")
                ? "lpad(s.stat_hour,2,'0')"
                : g.equals("MONTH") ? "date_format(s.stat_date,'%Y-%m')" : "date_format(s.stat_date,'%Y-%m-%d')";
    }

    public List<Map<String, Object>> trend(AnalyticsScope s, String g) {
        String table = g.equals("HOUR") ? "link_stats_hourly" : "link_stats_daily";
        return store.rows("select " + bucket(g) + " bucket,sum(s.pv) pv from " + table + " s" + filter(s)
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

    /** 按维度分别取前 top+1 条，保留截断标记，同时避免四次扫描同一日期范围。 */
    public Map<String, List<Map<String, Object>>> reportDimensions(AnalyticsScope s, int top) {
        String sql = "select dimension_type,dimension_value,pv from ("
                + "select s.dimension_type,s.dimension_value,sum(s.pv) pv,"
                + "row_number() over (partition by s.dimension_type order by sum(s.pv) desc,s.dimension_value) pos "
                + "from link_dimension_stats s" + filter(s)
                + " group by s.dimension_type,s.dimension_value) ranked where pos<=?"
                + " order by dimension_type,pos";
        var result = new HashMap<String, List<Map<String, Object>>>();
        for (var row : store.rows(sql, s.user(), s.id(), s.start(), s.end(), top + 1)) {
            result.computeIfAbsent(row.get("dimensionType").toString(), k -> new ArrayList<>())
                    .add(Map.of("value", row.get("dimensionValue"), "pv", row.get("pv")));
        }
        return result;
    }

    public List<Map<String, Object>> logs(AnalyticsScope s, LogCursor.Position position, int size) {
        var args = new ArrayList<Object>(Arrays.asList(args(s)));
        // 限定 idx_link_access 的时间范围，避免为了查旧日期从最新明细开始扫描。
        String filter = filter(s) + " and s.access_time>=? and s.access_time<?";
        var zone = java.time.ZoneId.of("Asia/Shanghai");
        args.add(java.sql.Timestamp.from(s.start().atStartOfDay(zone).toInstant()));
        args.add(java.sql.Timestamp.from(s.end().plusDays(1).atStartOfDay(zone).toInstant()));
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
        // 截止日之前有记录且最后访问不早于开始日，即区间内活跃。首次日期决定新老。
        return store.jdbc.queryForObject(
                "select count(*),coalesce(sum(first_seen>=?),0) from ("
                        + "select min(v.stat_date) first_seen from link_visitor_daily v" + membership
                        + " and v.stat_date<=? group by v.visitor_id having max(v.stat_date)>=?) active_visitors",
                (rs, i) -> new VisitorCounts(rs.getLong(1), rs.getLong(2)),
                s.start(), s.user(), s.id(), s.end(), s.start());
    }

    public List<Long> members(AnalyticsScope s) {
        return store.jdbc.queryForList(
                "select id from short_link where user_id=? and "
                        + (s.type().equals("LINK") ? "id=?" : "group_id=?") + " order by id",
                Long.class, s.user(), s.id());
    }

    public record CompareLink(String name, java.sql.Timestamp created) {
    }

    public Map<Long, CompareLink> compareLinks(long user, List<Long> ids) {
        var links = new HashMap<Long, CompareLink>();
        var params = new ArrayList<Object>(ids);
        params.add(user);
        store.jdbc.query("select id,name,created_at from short_link where id in ("
                + Store.slots(ids.size()) + ") and user_id=?", rs -> {
            links.put(rs.getLong(1), new CompareLink(rs.getString(2), rs.getTimestamp(3)));
        }, params.toArray());
        return links;
    }

    public record Comparison(Map<Long, Totals> totals, Map<Long, Map<String, Object>> buckets) {
    }

    // 同一粒度只取一次趋势、一次总览。累计范围内各链接可有不同的起始日期。
    public Comparison compare(List<AnalyticsScope> scopes, String g) {
        var params = new ArrayList<Object>();
        params.add(scopes.get(0).user());
        var ranges = new java.util.StringJoiner(" or ");
        for (var s : scopes) {
            ranges.add("(s.link_id=? and s.stat_date between ? and ?)");
            Collections.addAll(params, s.id(), s.start(), s.end());
        }
        String filter = " s join short_link l on l.id=s.link_id where l.user_id=? and (" + ranges + ")";
        var totals = new HashMap<Long, Totals>();
        var buckets = new HashMap<Long, Map<String, Object>>();
        boolean hourly = g.equals("HOUR");
        String table = hourly ? "link_stats_hourly" : "link_stats_daily";
        store.jdbc.query("select s.link_id," + bucket(g) + " bucket,sum(s.pv) from " + table + filter
                + " group by s.link_id,bucket", rs -> {
            long id = rs.getLong(1);
            buckets.computeIfAbsent(id, k -> new HashMap<>()).put(rs.getString(2), rs.getLong(3));
        }, params.toArray());
        // 单日从日表读取。跨日只对区间内的访客去重，PV 复用日表趋势。
        if (!hourly) {
            buckets.forEach((id, values) -> totals.put(id,
                    new Totals(values.values().stream().mapToLong(v -> ((Number) v).longValue()).sum(), 0)));
        }
        String sql = hourly ? "select s.link_id,s.uv,s.pv from link_stats_daily" + filter
                : "select s.link_id,count(distinct s.visitor_id) from link_visitor_daily" + filter
                + " group by s.link_id";
        store.jdbc.query(sql, rs -> {
            long id = rs.getLong(1);
            long pv = hourly ? rs.getLong(3) : totals.getOrDefault(id, new Totals(0, 0)).pv();
            totals.put(id, new Totals(pv, rs.getLong(2)));
        }, params.toArray());
        return new Comparison(totals, buckets);
    }
}
