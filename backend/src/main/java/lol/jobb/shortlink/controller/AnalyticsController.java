package lol.jobb.shortlink.controller;

import lol.jobb.shortlink.common.ApiResponse;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.service.IAnalyticsService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/analytics")
public class AnalyticsController {
    private final IAnalyticsService service;

    @GetMapping("/{operation:overview|trend|distribution|visitors|logs|report}")
    public Object query(@PathVariable("operation") String operation, @RequestParam Map<String, String> p) {
        var s = service.scope(p);
        Object data = switch (operation) {
            case "overview" -> service.overview(s);
            case "trend" -> service.trend(s, p.getOrDefault("granularity", "AUTO"));
            case "distribution" -> service.distribution(s, p.getOrDefault("dimensionType", "BROWSER"),
                    Integer.parseInt(p.getOrDefault("topN", "10")));
            case "visitors" -> service.visitors(s);
            case "logs" ->
                service.logs(s, p.getOrDefault("cursor", ""), Integer.parseInt(p.getOrDefault("pageSize", "20")));
            default -> service.report(s);
        };
        return ApiResponse.ok(data);
    }

    @PostMapping("/compare")
    public Object compare(@RequestBody Map<String, Object> p) {
        Problem.require(p.get("linkIds") instanceof List<?>, "请选择需要对比的链接");
        var ids = ((List<?>) p.get("linkIds")).stream().map(v -> Long.valueOf(v.toString())).toList();
        return ApiResponse.ok(service.compare(ids, p));
    }
}
