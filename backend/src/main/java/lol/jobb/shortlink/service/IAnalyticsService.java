package lol.jobb.shortlink.service;

import lol.jobb.shortlink.domain.dto.AnalyticsScope;

import java.util.List;
import java.util.Map;

/** 访问统计查询。 */
public interface IAnalyticsService {
    AnalyticsScope scope(Map<String, ?> req);

    Map<String, Object> overview(AnalyticsScope s);

    Object trend(AnalyticsScope s, String granularity);

    Object distribution(AnalyticsScope s, String dimension, int top);

    Object visitors(AnalyticsScope s);

    Object logs(AnalyticsScope s, String cursor, int size);

    Object compare(List<Long> ids, Map<String, ?> req);

    Object report(AnalyticsScope s);

    List<Long> members(AnalyticsScope s);
}
