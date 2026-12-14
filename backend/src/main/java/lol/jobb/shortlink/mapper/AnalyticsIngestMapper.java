package lol.jobb.shortlink.mapper;

import lol.jobb.shortlink.analytics.EventParser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.TreeMap;

@Repository
@RequiredArgsConstructor
public class AnalyticsIngestMapper {
    private final Store store;

    public void recordRejected(String messageId) {
        store.jdbc.update("insert ignore into analytics_rejected_event(message_id,reason) values(?,?)",
                messageId, "INVALID_OR_EXPIRED");
    }

    public void insertEvent(EventParser.Parsed p, byte[] batch) {
        var e = p.event();
        var d = p.dimensions();
        store.jdbc.update("insert into "
                + "link_access_log(event_id,ingest_batch_id,link_id,visitor_id,browser,"
                + "os,device,source_domain,user_agent,access_time,stat_date,stat_hour) "
                + "select ?,?,?,?,?,?,?,?,?,?,?,? from short_link where id=? on duplicate key update "
                + "event_id=link_access_log.event_id", p.eventId(), batch, e.linkId(), p.visitor(),
                d.get("BROWSER"), d.get("OS"), d.get("DEVICE"), d.get("SOURCE"), e.userAgent(),
                java.sql.Timestamp.from(e.accessTime()), p.date(), p.hour(), e.linkId());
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
        var columns = new TreeMap<String, String>(
                Map.of("BROWSER", "browser", "OS", "os", "DEVICE", "device", "SOURCE", "source_domain"));
        for (var entry : columns.entrySet()) {
            store.jdbc.update(
                    "insert into link_dimension_stats(link_id,stat_date,dimension_type,dimension_value,pv) "
                            + "select link_id,stat_date,?," + entry.getValue()
                            + ",count(*) from link_access_log where ingest_batch_id=? group by link_id,stat_date,"
                            + entry.getValue() + " order by link_id,stat_date," + entry.getValue()
                            + " on duplicate key update pv=link_dimension_stats.pv+values(pv)",
                    entry.getKey(), batch);
        }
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
