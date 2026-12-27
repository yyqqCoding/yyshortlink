package lol.jobb.shortlink.service.impl;

import lol.jobb.shortlink.analytics.EventParser;
import lol.jobb.shortlink.mapper.AnalyticsIngestMapper;
import lol.jobb.shortlink.service.IAnalyticsIngestService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.TreeMap;
import java.util.UUID;

/** 访问事件入库业务实现。 */
@Service
public class AnalyticsIngestServiceImpl implements IAnalyticsIngestService {
    private final AnalyticsIngestMapper mapper;

    public AnalyticsIngestServiceImpl(AnalyticsIngestMapper mapper) {
        this.mapper = mapper;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @Override
    public void ingest(List<EventParser.Parsed> input) {
        byte[] batch = EventParser.uuid(UUID.randomUUID().toString());
        var events = new TreeMap<String, EventParser.Parsed>();
        for (var e : input) {
            events.put(e.event().eventId(), e);
        }
        if (!events.isEmpty() && mapper.insertEvents(events.values(), batch) > 0) {
            mapper.aggregate(batch);
        }
    }

    @org.springframework.scheduling.annotation.Scheduled(cron = "0 30 3 * * *", zone = "Asia/Shanghai")
    public void retention() {
        mapper.deleteExpiredRejections();
        int n;
        do {
            n = mapper.deleteExpiredLogs();
        } while (n == 5000);
    }
}
