package lol.jobb.shortlink.analytics;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.domain.dto.AnalyticsScope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

@Component
public class LogCursor {
    private final byte[] secret;

    public LogCursor(@Value("${shortlink.jwt-secret}") String secret) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    public record Position(Instant time, long id) {
    }

    private byte[] sign(String value) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String scope(AnalyticsScope s) {
        return s.user() + "|" + s.type() + "|" + s.id() + "|" + s.start() + "|" + s.end();
    }

    public String encode(AnalyticsScope s, Map<String, Object> row) {
        Object rawTime = row.get("accessTime");
        Instant time = rawTime instanceof java.sql.Timestamp timestamp
                ? timestamp.toInstant()
                : rawTime instanceof Instant instant ? instant : Instant.parse(rawTime.toString());
        String body = scope(s) + "|" + time + "|" + row.get("id") + "|"
                + Instant.now().plusSeconds(3600).getEpochSecond();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(body.getBytes(StandardCharsets.UTF_8)) + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(body));
    }

    public Position decode(AnalyticsScope s, String value) {
        if (value == null || value.isBlank() || value.equals("0")) {
            return null;
        }
        try {
            if (value.length() > 1024) {
                throw new IllegalArgumentException();
            }
            var parts = value.split("[.]");
            if (parts.length != 2) {
                throw new IllegalArgumentException();
            }
            String body = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(sign(body), Base64.getUrlDecoder().decode(parts[1]))) {
                throw new IllegalArgumentException();
            }
            String[] fields = body.split("[|]");
            if (fields.length != 8 || !body.startsWith(scope(s) + "|")
                    || Long.parseLong(fields[7]) < Instant.now().getEpochSecond()) {
                throw new IllegalArgumentException();
            }
            long id = Long.parseLong(fields[6]);
            if (id <= 0) {
                throw new IllegalArgumentException();
            }
            Instant time = Instant.parse(fields[5]);
            if (time.isAfter(Instant.now().plusSeconds(300))
                    || time.isBefore(s.start().atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toInstant())
                    || !time.isBefore(
                            s.end().plusDays(1).atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toInstant())) {
                throw new IllegalArgumentException();
            }
            return new Position(time, id);
        } catch (Exception invalid) {
            throw new Problem(400, "分页游标已失效或查询条件已变化，请刷新列表");
        }
    }
}
