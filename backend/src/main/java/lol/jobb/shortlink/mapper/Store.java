package lol.jobb.shortlink.mapper;

import lol.jobb.shortlink.common.Problem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
class Store {
    final JdbcTemplate jdbc;

    public Store(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbc.queryForList(sql, args).stream().map(Store::publicRow).toList();
    }

    public Map<String, Object> one(String sql, Object... args) {
        var all = rows(sql, args);
        if (all.isEmpty()) {
            throw Problem.missing();
        }
        return all.get(0);
    }

    public long count(String sql, Object... args) {
        Long x = jdbc.queryForObject(sql, Long.class, args);
        return x == null ? 0 : x;
    }

    public static Map<String, Object> publicRow(Map<String, Object> row) {
        var result = new LinkedHashMap<String, Object>();
        row.forEach((key, value) -> {
            StringBuilder b = new StringBuilder();
            boolean cap = false;
            for (char c : key.toCharArray()) {
                if (c == '_') {
                    cap = true;
                } else {
                    b.append(cap ? Character.toUpperCase(c) : c);
                    cap = false;
                }
            }
            String k = b.toString();
            if (value != null && (k.equals("id") || k.endsWith("Id"))) {
                value = value.toString();
            }
            if (value instanceof java.sql.Timestamp t) {
                value = t.toInstant().toString();
            }
            if (value instanceof LocalDateTime t) {
                value = t.toInstant(ZoneOffset.UTC).toString();
            }
            result.put(k, value);
        });
        return result;
    }

    public static String slots(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }
}
