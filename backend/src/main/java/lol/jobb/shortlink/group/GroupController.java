package lol.jobb.shortlink.group;
import lol.jobb.shortlink.common.ApiResponse;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import java.util.*;
@RestController @RequestMapping("/api/groups")
public class GroupController {
 private final GroupService service;public GroupController(GroupService service){this.service=service;}
 public record Name(String name){} public record Order(List<Long> groupIds){}
 @GetMapping public Object list(){return ApiResponse.ok(service.list());}
 @PostMapping @ResponseStatus(HttpStatus.CREATED) public Object create(@RequestBody Name req){return ApiResponse.ok(service.create(req.name()));}
 @PatchMapping("/{id}") public Object rename(@PathVariable("id") long id,@RequestBody Name req){return ApiResponse.ok(service.rename(id,req.name()));}
 @DeleteMapping("/{id}") public Object delete(@PathVariable("id") long id){return ApiResponse.ok(service.delete(id));}
 @PutMapping("/order") @ResponseStatus(HttpStatus.NO_CONTENT) public void order(@RequestBody Order req){service.reorder(req.groupIds());}
}
