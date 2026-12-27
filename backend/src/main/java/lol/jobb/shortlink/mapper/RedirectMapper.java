package lol.jobb.shortlink.mapper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class RedirectMapper {
    private final Store store;

    public List<Map<String, Object>> indexPage(long cursor) {
        return store.rows("select id,short_code from short_link where id>? and status<>2 order by id limit 1000",
                cursor);
    }

    public void enqueueIndex(List<String> codes) {
        // 新短码受唯一约束保护，若已有待办则保留原有的失效请求。
        String values = String.join(",", java.util.Collections.nCopies(codes.size(), "(?,0)"));
        store.jdbc.update("insert into cache_invalidation(short_code,needs_eviction) values " + values
                + " on duplicate key update short_code=cache_invalidation.short_code", codes.toArray());
    }

    public void enqueueEviction(List<String> codes) {
        String values = String.join(",", java.util.Collections.nCopies(codes.size(), "(?,1)"));
        // 同一毫秒内再次更新也要推进版本，防止旧任务误删新任务。
        store.jdbc.update("insert into cache_invalidation(short_code,needs_eviction) values " + values
                + " on duplicate key update needs_eviction=1,"
                + "updated_at=greatest(utc_timestamp(3),timestampadd(microsecond,1000,updated_at))",
                codes.toArray());
    }

    public boolean hasPending() {
        return store.count("select exists(select 1 from cache_invalidation)") != 0;
    }

    public record Pending(String code, Timestamp version, boolean evict, boolean index) {
    }

    public List<Pending> pending() {
        return store.jdbc.query("select c.short_code,c.updated_at,c.needs_eviction,coalesce(l.status,2)<>2 "
                + "from cache_invalidation c left join short_link l on l.short_code=c.short_code "
                + "order by c.updated_at,c.short_code limit 100",
                (rs, i) -> new Pending(rs.getString(1), rs.getTimestamp(2), rs.getBoolean(3), rs.getBoolean(4)));
    }

    public void completeIndex(List<String> codes) {
        if (!codes.isEmpty()) {
            // 并发编辑会把任务升级为失效。即使读过队列，也必须在 DELETE 时再次检查。
            store.jdbc.update("delete from cache_invalidation where needs_eviction=0 and short_code in ("
                    + Store.slots(codes.size()) + ")", codes.toArray());
        }
    }

    public void complete(String code, Timestamp version) {
        store.jdbc.update("delete from cache_invalidation where short_code=? and updated_at=? and needs_eviction=1",
                code, version);
    }
}
