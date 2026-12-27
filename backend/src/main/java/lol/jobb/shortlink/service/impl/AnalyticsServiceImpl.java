package lol.jobb.shortlink.service.impl;

import lol.jobb.shortlink.analytics.LogCursor;
import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.domain.dto.AnalyticsScope;
import lol.jobb.shortlink.mapper.AnalyticsMapper;
import lol.jobb.shortlink.service.IAnalyticsService;
import lol.jobb.shortlink.service.IKeyService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 访问统计查询业务实现。 */
@Service
public class AnalyticsServiceImpl implements IAnalyticsService {
    private final AnalyticsMapper mapper;
    private final LogCursor cursors;
    private final IKeyService limits;

    public AnalyticsServiceImpl(AnalyticsMapper mapper, LogCursor cursors, IKeyService limits) {
        this.mapper = mapper;
        this.cursors = cursors;
        this.limits = limits;
    }

    @Override
    public AnalyticsScope scope(Map<String, ?> req) {
        limits.limit("analytics:" + Actor.current().userId(), 240, 1);
        String type = Objects.toString(req.get("scopeType"), "GROUP");
        Problem.require(Set.of("LINK", "GROUP").contains(type), "统计范围无效");
        long id = Long.parseLong(Objects.toString(req.get("scopeId"), "0"));
        long user = Actor.current().userId();
        if (!mapper.ownsScope(type, id, user)) {
            throw Problem.missing();
        }
        return datedScope(req, type, id, user, LocalDate.now(ZoneId.of("Asia/Shanghai")),
                () -> mapper.firstCreated(type, user, id));
    }

    private AnalyticsScope datedScope(Map<String, ?> req, String type, long id, long user, LocalDate today,
            java.util.function.Supplier<java.sql.Timestamp> created) {
        LocalDate start, end = today;
        String range = Objects.toString(req.get("range"), "LAST_7_DAYS");
        start = switch (range) {
            case "TODAY" -> today;
            case "YESTERDAY" -> {
                end = today.minusDays(1);
                yield end;
            }
            case "LAST_7_DAYS" -> today.minusDays(6);
            case "LAST_30_DAYS" -> today.minusDays(29);
            case "ALL" -> {
                var first = created.get();
                yield first == null ? today : first.toInstant().atZone(ZoneId.of("Asia/Shanghai")).toLocalDate();
            }
            case "CUSTOM" -> {
                end = LocalDate.parse(Objects.toString(req.get("endDate"), ""));
                yield LocalDate.parse(Objects.toString(req.get("startDate"), ""));
            }
            default -> throw new Problem(400, "日期范围无效");
        };
        Problem.require(!start.isAfter(end) && !end.isAfter(today) && !start.isBefore(LocalDate.of(1970, 1, 1)),
                "日期范围无效");
        Problem.require(java.time.temporal.ChronoUnit.DAYS.between(start, end) <= 3660, "日期范围最多支持10年");
        return new AnalyticsScope(type, id, user, start, end);
    }

    @Transactional(readOnly = true)
    @Override
    public Map<String, Object> overview(AnalyticsScope s) {
        return overview(s, mapper.totals(s));
    }

    private Map<String, Object> overview(AnalyticsScope s, AnalyticsMapper.Totals counts) {
        var result = new LinkedHashMap<String, Object>();
        result.put("pv", counts.pv());
        result.put("uv", counts.uv());
        result.put("startDate", s.start());
        result.put("endDate", s.end());
        result.put("timezone", "Asia/Shanghai");
        result.put("generatedAt", Instant.now().toString());
        return result;
    }

    @Override
    public Object trend(AnalyticsScope s, String granularity) {
        String g = granularity(s, granularity);
        var values = new HashMap<String, Object>();
        for (var r : mapper.trend(s, g)) {
            values.put(r.get("bucket").toString(), r.get("pv"));
        }
        return renderTrend(s, g, values);
    }

    private String granularity(AnalyticsScope s, String granularity) {
        long days = java.time.temporal.ChronoUnit.DAYS.between(s.start(), s.end()) + 1;
        String g = granularity == null ? "AUTO" : granularity;
        Problem.require(Set.of("AUTO", "HOUR", "DAY", "MONTH").contains(g), "趋势粒度无效");
        if (g.equals("AUTO")) {
            g = days == 1 ? "HOUR" : days <= 366 ? "DAY" : "MONTH";
        }
        if (g.equals("HOUR")) {
            Problem.require(days == 1, "小时趋势仅支持单日");
        }
        return g;
    }

    private Object renderTrend(AnalyticsScope s, String g, Map<String, Object> values) {
        var output = new ArrayList<Map<String, Object>>();
        if (g.equals("HOUR")) {
            for (int i = 0; i < 24; i++) {
                String b = i < 10 ? "0" + i : Integer.toString(i);
                output.add(Map.of("bucket", b, "pv", values.getOrDefault(b, 0)));
            }
        } else {
            var cursor = g.equals("MONTH") ? s.start().withDayOfMonth(1) : s.start();
            while (!cursor.isAfter(s.end())) {
                String b = g.equals("MONTH") ? cursor.toString().substring(0, 7) : cursor.toString();
                output.add(Map.of("bucket", b, "pv", values.getOrDefault(b, 0)));
                Problem.require(output.size() <= 366, "范围过大，请缩短日期");
                cursor = g.equals("MONTH") ? cursor.plusMonths(1) : cursor.plusDays(1);
            }
        }
        return output;
    }

    @Override
    public Object distribution(AnalyticsScope s, String dimension, int top) {
        Problem.require(Set.of("BROWSER", "OS", "DEVICE", "SOURCE", "HOUR", "WEEKDAY").contains(dimension),
                "维度无效");
        Problem.require(top >= 1 && top <= 100, "Top N范围为1至100");
        return distributionResult(dimension, top, mapper.distribution(s, dimension, top));
    }

    private Object distributionResult(String dimension, int top, List<Map<String, Object>> rows) {
        return Map.of("dimensionType", dimension, "items", rows.subList(0, Math.min(top, rows.size())),
                "truncated", rows.size() > top);
    }

    @Override
    public Object visitors(AnalyticsScope s) {
        return visitorResult(mapper.countVisitors(s));
    }

    private Object visitorResult(AnalyticsMapper.VisitorCounts counts) {
        long total = counts.total();
        long fresh = counts.fresh();
        var result = new LinkedHashMap<String, Object>();
        result.put("newUv", fresh);
        result.put("returningUv", total - fresh);
        result.put("totalUv", total);
        result.put("classificationBasis", "FIRST_SEEN_IN_SCOPE");
        result.put("classificationNote", "按所选范围当前包含的链接及已留存历史，判断访客在该范围内的首次访问日期；链接移动会改变历史范围归属");
        return result;
    }

    @Override
    public Object logs(AnalyticsScope s, String cursor, int size) {
        Problem.require(size >= 1 && size <= 100, "分页范围为1至100");
        var position = cursors.decode(s, cursor);
        var rows = mapper.logs(s, position, size);
        boolean more = rows.size() > size;
        if (more) {
            rows = new ArrayList<>(rows.subList(0, size));
        }
        return Map.of("records", rows, "hasMore", more, "nextCursor",
                more ? cursors.encode(s, rows.get(rows.size() - 1)) : "");
    }

    @Override
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Object compare(List<Long> ids, Map<String, ?> req) {
        Problem.require(
                ids != null && ids.size() >= 2 && ids.size() <= 20 && ids.stream().noneMatch(Objects::isNull)
                        && new HashSet<>(ids).size() == ids.size(),
                "对比需要2至20条不同链接");
        long user = Actor.current().userId();
        limits.limit("analytics:" + user, 240, ids.size());
        var links = mapper.compareLinks(user, ids);
        if (links.size() != ids.size()) {
            throw Problem.missing();
        }
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        var groups = new HashMap<String, List<AnalyticsScope>>();
        for (long id : ids) {
            var s = datedScope(req, "LINK", id, user, today, links.get(id)::created);
            groups.computeIfAbsent(granularity(s, "AUTO"), k -> new ArrayList<>()).add(s);
        }
        var results = new HashMap<Long, Object>();
        groups.forEach((g, scopes) -> {
            var data = mapper.compare(scopes, g);
            for (var s : scopes) {
                long id = s.id();
                var counts = data.totals().getOrDefault(id, new AnalyticsMapper.Totals(0, 0));
                results.put(id, Map.of("linkId", Long.toString(id), "name", links.get(id).name(),
                        "overview", overview(s, counts),
                        "trend", renderTrend(s, g, data.buckets().getOrDefault(id, Map.of()))));
            }
        });
        return ids.stream().map(results::get).toList();
    }

    @Override
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Object report(AnalyticsScope s) {
        var counts = mapper.countVisitors(s);
        var dimensions = mapper.reportDimensions(s, 10);
        var distributions = new LinkedHashMap<String, Object>();
        for (String d : List.of("BROWSER", "DEVICE", "OS", "SOURCE")) {
            distributions.put(d, distributionResult(d, 10, dimensions.getOrDefault(d, List.of())));
        }
        return Map.of("overview", overview(s, new AnalyticsMapper.Totals(mapper.pageViews(s), counts.total())),
                "trend", trend(s, "AUTO"),
                "distributions", distributions, "visitors", visitorResult(counts),
                "generatedAt", Instant.now().toString());
    }

    @Override
    public List<Long> members(AnalyticsScope s) {
        return mapper.members(s);
    }
}
