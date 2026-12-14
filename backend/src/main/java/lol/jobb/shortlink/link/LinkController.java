package lol.jobb.shortlink.link;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import lol.jobb.shortlink.common.ApiResponse;
@RestController @RequestMapping("/api/links")
public class LinkController {
 private final LinkService service;public LinkController(LinkService service){this.service=service;}
 public record Batch(List<LinkService.Create> items){} public record Change(List<Long> linkIds,Long groupId,Integer status){}
 @PostMapping @ResponseStatus(HttpStatus.CREATED) public Object create(@RequestBody LinkService.Create req){return ApiResponse.ok(service.create(req));}
 @PostMapping("/batch") @ResponseStatus(HttpStatus.CREATED) public Object batch(@RequestBody Batch req){return ApiResponse.ok(service.batch(req.items()));}
 @GetMapping public Object list(@RequestParam(name="groupId",required=false)Long groupId,@RequestParam(name="keyword",required=false)String keyword,@RequestParam(name="status",required=false)String status,@RequestParam(name="page",defaultValue="1")int page,@RequestParam(name="pageSize",defaultValue="20")int pageSize){return ApiResponse.ok(service.list(groupId,keyword,status,page,pageSize));}
 @GetMapping("/{id}") public Object get(@PathVariable("id") long id){return ApiResponse.ok(service.detail(id));}
 @PatchMapping("/{id}") public Object update(@PathVariable("id") long id,@RequestBody Map<String,Object> req){return ApiResponse.ok(service.update(id,req));}
 @PatchMapping("/{id}/status") public Object status(@PathVariable("id") long id,@RequestBody Change req){return ApiResponse.ok(service.change(List.of(id),"status",null,req.status()));}
 @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void delete(@PathVariable("id") long id){service.change(List.of(id),"delete",null,null);}
 @PostMapping("/batch/{operation:move|status|delete}") public Object change(@PathVariable("operation") String operation,@RequestBody Change req){return ApiResponse.ok(service.change(req.linkIds(),operation,req.groupId(),req.status()));}
}
