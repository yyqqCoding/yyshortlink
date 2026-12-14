package lol.jobb.shortlink.export;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.core.io.FileSystemResource;
import java.util.*;
import lol.jobb.shortlink.common.ApiResponse;
@RestController @RequestMapping("/api/exports")
public class ExportController {
 private final ExportService service;public ExportController(ExportService service){this.service=service;}
 @PostMapping public ResponseEntity<?> create(@RequestBody Map<String,Object> req){return ResponseEntity.accepted().body(ApiResponse.ok(service.create(req)));}
 @GetMapping public Object list(@RequestParam(name="page",defaultValue="1")int page,@RequestParam(name="pageSize",defaultValue="20")int pageSize){return ApiResponse.ok(service.list(page,pageSize));}
 @GetMapping("/{id}") public Object status(@PathVariable("id") long id){return ApiResponse.ok(service.status(id));}
 @GetMapping("/{id}/download") public ResponseEntity<?> download(@PathVariable("id") long id){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Content-Disposition","attachment; filename=jobb-export-"+id+".xlsx").contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")).body(new FileSystemResource(service.download(id)));}
}
