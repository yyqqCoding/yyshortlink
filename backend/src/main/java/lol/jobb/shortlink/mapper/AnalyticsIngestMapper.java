package lol.jobb.shortlink.mapper;

import lol.jobb.shortlink.analytics.EventParser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;

@Repository
@RequiredArgsConstructor
public class AnalyticsIngestMapper {
    private final Store store;

    public void recordRejected(String messageId) {
        store.jdbc.update("insert ignore into analytics_rejected_event(message_id,reason) values(?,?)",
                messageId, "INVALID_OR_EXPIRED");
    }

    /** 单条直接写，批量先查验所有链接，再一次写入。软删除不影响已发生的跳转。 */
    public int insertEvents(Collection<EventParser.Parsed> events, byte[] batch) {
        boolean single = events.size() == 1;
        var existing = new HashSet<Long>();
        if (!single) {
            var ids = events.stream().map(p -> p.event().linkId()).distinct().toList();
            existing.addAll(store.jdbc.queryForList("select id from short_link where id in ("
                    + Store.slots(ids.size()) + ")", Long.class, ids.toArray()));
        }
        var args = new ArrayList<Object>(events.size() * 12);
        int rows = 0;
        for (var p : events) {
            var e = p.event();
            if (!single && !existing.contains(e.linkId())) {
                continue;
            }
            var d = p.dimensions();
            Collections.addAll(args, p.eventId(), batch, e.linkId(), p.visitor(),
                    d.get("BROWSER"), d.get("OS"), d.get("DEVICE"), d.get("SOURCE"), e.userAgent(),
                    java.sql.Timestamp.from(e.accessTime().truncatedTo(java.time.temporal.ChronoUnit.MILLIS)),
                    p.date(), p.hour());
            rows++;
        }
        if (rows == 0) {
            return 0;
        }
        // 重投时保留原始批号，后续聚合只读取这次真正新增的行。
        String values;
        if (single) {
            args.add(events.iterator().next().event().linkId());
            values = "select " + Store.slots(12) + " from short_link where id=?";
        } else {
            values = "values " + String.join(",", Collections.nCopies(rows, "(" + Store.slots(12) + ")"));
        }
        return store.jdbc.update("insert into link_access_log(event_id,ingest_batch_id,link_id,visitor_id,browser,"
                + "os,device,source_domain,user_agent,access_time,stat_date,stat_hour) " + values
                + " on duplicate key update event_id=link_access_log.event_id", args.toArray());
    }

    public void aggregate(byte[] batch) {
        store.jdbc.update("insert into link_visitor_daily(link_id,stat_date,visitor_id,first_batch_id) select "
                + "distinct link_id,stat_date,visitor_id,? from link_access_log where ingest_batch_id=? order "
                + "by link_id,stat_date,visitor_id on duplicate key update "
                + "visitor_id=link_visitor_daily.visitor_id", batch, batch);
        store.jdbc.update("insert into link_stats_daily(link_id,stat_date,pv,uv) select "
                + "l.link_id,l.stat_date,count(*),coalesce((select count(*) from link_visitor_daily v where "
                + "v.link_id=l.link_id and v.stat_date=l.stat_date and v.first_batch_id=?),0) from "
                + "link_access_log l where l.ingest_batch_id=? group by l.link_id,l.stat_date order by "
                + "l.link_id,l.stat_date on duplicate key update "
                + "pv=link_stats_daily.pv+values(pv),uv=link_stats_daily.uv+values(uv)", batch, batch);
        store.jdbc.update("insert into link_stats_hourly(link_id,stat_date,stat_hour,pv) select "
                + "link_id,stat_date,stat_hour,count(*) from link_access_log where ingest_batch_id=? group by "
                + "link_id,stat_date,stat_hour order by link_id,stat_date,stat_hour on duplicate key update "
                + "pv=link_stats_hourly.pv+values(pv)", batch);
        // 每批最多 32 条新增明细，先按批号定位再展开四维。重投的旧批号不参与累加。
        store.jdbc.update("""
                insert into link_dimension_stats(link_id,stat_date,dimension_type,dimension_value,pv)
                select d.link_id,d.stat_date,d.kind,d.val,count(*)
                from (
                    select l.link_id,l.stat_date,k.kind,
                           case k.kind when 'BROWSER' then l.browser when 'DEVICE' then l.device
                                       when 'OS' then l.os else l.source_domain end as val
                    from link_access_log l
                    straight_join (select 'BROWSER' kind union all select 'DEVICE'
                                union all select 'OS' union all select 'SOURCE') k
                    where l.ingest_batch_id=?
                ) d
                group by d.link_id,d.stat_date,d.kind,d.val
                order by d.link_id,d.stat_date,d.kind,d.val
                on duplicate key update pv=link_dimension_stats.pv+values(pv)
                """, batch);
    }

    public int deleteExpiredRejections() {
        return store.jdbc
                .update("delete from analytics_rejected_event where created_at<utc_timestamp()-interval 30 day");
    }

    public int deleteExpiredLogs() {
        return store.jdbc.update(
                "delete from link_access_log where access_time<utc_timestamp()-interval 90 day limit 5000");
    }
}
