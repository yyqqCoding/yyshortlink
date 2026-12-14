package lol.jobb.shortlink.mq;

import java.time.Instant;

public record AccessEvent(int schemaVersion, String eventId, long linkId, String visitorId, String userAgent,
        String referer, Instant accessTime) {
}
