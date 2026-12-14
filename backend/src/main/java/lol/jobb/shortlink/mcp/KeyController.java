package lol.jobb.shortlink.mcp;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import lol.jobb.shortlink.common.ApiResponse;
@RestController @RequestMapping("/api/api-keys")
public class KeyController {
 private final KeyService service;public KeyController(KeyService service){this.service=service;}
 public record Create(String name,String permission,String expireAt){}
 @GetMapping public Object list(@RequestParam(name="page",defaultValue="1")int page,@RequestParam(name="pageSize",defaultValue="20")int pageSize){return ApiResponse.ok(service.list(page,pageSize));}
 @PostMapping public ResponseEntity<?> create(@RequestBody Create req){return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(ApiResponse.ok(service.create(req.name(),req.permission()==null?"READ_ONLY":req.permission(),req.expireAt())));}
 @PostMapping("/{id}/revoke") public Object revoke(@PathVariable("id") long id){service.revoke(id);return ApiResponse.ok();}
}
