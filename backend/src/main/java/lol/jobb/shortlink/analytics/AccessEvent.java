package lol.jobb.shortlink.analytics;
import java.time.*;
public record AccessEvent(int schemaVersion,String eventId,long linkId,String visitorId,String userAgent,String referer,Instant accessTime){}
