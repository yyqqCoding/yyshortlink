package lol.jobb.shortlink.controller;

import lol.jobb.shortlink.common.ApiResponse;
import lol.jobb.shortlink.domain.dto.GroupNameDTO;
import lol.jobb.shortlink.domain.dto.GroupOrderDTO;
import lol.jobb.shortlink.service.IGroupService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/groups")
public class GroupController {
    private final IGroupService service;

    @GetMapping
    public Object list() {
        return ApiResponse.ok(service.list());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Object create(@RequestBody GroupNameDTO req) {
        return ApiResponse.ok(service.create(req.name()));
    }

    @PatchMapping("/{id}")
    public Object rename(@PathVariable("id") long id, @RequestBody GroupNameDTO req) {
        return ApiResponse.ok(service.rename(id, req.name()));
    }

    @DeleteMapping("/{id}")
    public Object delete(@PathVariable("id") long id) {
        return ApiResponse.ok(service.delete(id));
    }

    @PutMapping("/order")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void order(@RequestBody GroupOrderDTO req) {
        service.reorder(req.groupIds());
    }
}
