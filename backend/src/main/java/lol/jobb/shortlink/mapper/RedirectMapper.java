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

    public void enqueue(String code) {
        store.jdbc.update("insert into cache_invalidation(short_code) values(?) on duplicate key update "
                + "updated_at=utc_timestamp(3)", code);
    }

    public List<Map<String, Object>> pending() {
        return store.rows("select short_code,updated_at from cache_invalidation order by updated_at limit 100");
    }

    public void complete(String code, Timestamp version) {
        store.jdbc.update("delete from cache_invalidation where short_code=? and updated_at=?", code, version);
    }
}
