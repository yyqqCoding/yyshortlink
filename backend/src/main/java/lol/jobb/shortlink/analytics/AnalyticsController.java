package lol.jobb.shortlink.analytics;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import lol.jobb.shortlink.common.ApiResponse;
@RestController @RequestMapping("/api/analytics")
public class AnalyticsController {
 private final AnalyticsQuery service;public AnalyticsController(AnalyticsQuery service){this.service=service;}
 @GetMapping("/{operation:overview|trend|distribution|visitors|logs|report}") public Object query(@PathVariable("operation") String operation,@RequestParam Map<String,String> p){var s=service.scope(p);Object data=switch(operation){case "overview"->service.overview(s);case "trend"->service.trend(s,p.getOrDefault("granularity","AUTO"));case "distribution"->service.distribution(s,p.getOrDefault("dimensionType","BROWSER"),Integer.parseInt(p.getOrDefault("topN","10")));case "visitors"->service.visitors(s);case "logs"->service.logs(s,p.getOrDefault("cursor",""),Integer.parseInt(p.getOrDefault("pageSize","20")));default->service.report(s);};return ApiResponse.ok(data);}
 @PostMapping("/compare") public Object compare(@RequestBody Map<String,Object> p){lol.jobb.shortlink.common.Problem.require(p.get("linkIds") instanceof List<?>,"请选择需要对比的链接");var ids=((List<?>)p.get("linkIds")).stream().map(v->Long.valueOf(v.toString())).toList();return ApiResponse.ok(service.compare(ids,p));}
}
