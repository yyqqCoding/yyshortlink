package lol.jobb.shortlink.analytics;

import lol.jobb.shortlink.mq.AccessEvent;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

@Component
public class EventParser {

    public record Parsed(AccessEvent event, byte[] eventId, byte[] visitor, LocalDate date, int hour,
            Map<String, String> dimensions) {
    }

    public static byte[] uuid(String text) {
        UUID u = UUID.fromString(text);
        return ByteBuffer.allocate(16).putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits())
                .array();
    }

    public Parsed parse(AccessEvent e) {
        if (e.schemaVersion() != 1 || e.linkId() <= 0 || e.accessTime() == null
                || e.accessTime().isAfter(Instant.now().plusSeconds(300))
                || e.accessTime().isBefore(Instant.now().minus(Duration.ofDays(90)))) {
            throw new IllegalArgumentException("Invalid access event");
        }
        var d = new TreeMap<String, String>();
        for (String k : List.of("BROWSER", "OS", "DEVICE", "SOURCE")) {
            d.put(k, "UNKNOWN");
        }
        String rawAgent = Objects.toString(e.userAgent(), "");
        if (rawAgent.length() > 1024) {
            throw new IllegalArgumentException("Invalid user agent length");
        }
        String ua = rawAgent.toLowerCase(java.util.Locale.ROOT);
        d.put("BROWSER",
                ua.contains("edg/")
                        ? "Edge"
                        : ua.contains("opr/")
                                ? "Opera"
                                : ua.contains("firefox/")
                                        ? "Firefox"
                                        : ua.contains("chrome/")
                                                ? "Chrome"
                                                : ua.contains("safari/") ? "Safari" : "UNKNOWN");
        d.put("OS", ua.contains("android")
                ? "Android"
                : ua.contains("iphone") || ua.contains("ipad")
                        ? "iOS"
                        : ua.contains("windows")
                                ? "Windows"
                                : ua.contains("mac os") ? "macOS" : ua.contains("linux") ? "Linux" : "UNKNOWN");
        d.put("DEVICE", ua.contains("ipad") || ua.contains("tablet")
                ? "Tablet"
                : ua.contains("mobile") || ua.contains("iphone") || ua.contains("android") ? "Mobile" : "Desktop");
        try {
            var ref = URI.create(Objects.toString(e.referer(), ""));
            String host = ref.getHost();
            if (host != null && host.length() <= 253 && Set.of("http", "https").contains(ref.getScheme())) {
                d.put("SOURCE", host.toLowerCase(java.util.Locale.ROOT));
            }
        } catch (Exception ignored) {
        }
        var time = e.accessTime().atZone(ZoneId.of("Asia/Shanghai"));
        return new Parsed(e, uuid(e.eventId()), uuid(e.visitorId()), time.toLocalDate(), time.getHour(), d);
    }
}
