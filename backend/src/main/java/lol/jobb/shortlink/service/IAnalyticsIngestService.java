package lol.jobb.shortlink.service;

import lol.jobb.shortlink.analytics.EventParser;

import java.util.List;

/** 访问事件入库。 */
public interface IAnalyticsIngestService {
    void ingest(List<EventParser.Parsed> input);
}
