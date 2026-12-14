package lol.jobb.shortlink.controller;

import lol.jobb.shortlink.common.ApiResponse;
import lol.jobb.shortlink.domain.dto.LinkBatchDTO;
import lol.jobb.shortlink.domain.dto.LinkChangeDTO;
import lol.jobb.shortlink.domain.dto.LinkCreateDTO;
import lol.jobb.shortlink.domain.vo.LinkVO;
import lol.jobb.shortlink.service.ILinkService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/links")
public class LinkController {
    private final ILinkService service;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<LinkVO> create(@RequestBody LinkCreateDTO req) {
        return ApiResponse.ok(service.create(req));
    }

    @PostMapping("/batch")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<List<LinkVO>> batch(@RequestBody LinkBatchDTO req) {
        return ApiResponse.ok(service.batch(req.items()));
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> list(@RequestParam(name = "groupId", required = false) Long groupId,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return ApiResponse.ok(service.list(groupId, keyword, status, page, pageSize));
    }

    @GetMapping("/{id}")
    public ApiResponse<LinkVO> get(@PathVariable("id") long id) {
        return ApiResponse.ok(service.detail(id));
    }

    @PatchMapping("/{id}")
    public ApiResponse<LinkVO> update(@PathVariable("id") long id, @RequestBody Map<String, Object> req) {
        return ApiResponse.ok(service.update(id, req));
    }

    @PatchMapping("/{id}/status")
    public ApiResponse<Map<String, Integer>> status(@PathVariable("id") long id, @RequestBody LinkChangeDTO req) {
        return ApiResponse.ok(service.change(List.of(id), "status", null, req.status()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") long id) {
        service.change(List.of(id), "delete", null, null);
    }

    @PostMapping("/batch/{operation:move|status|delete}")
    public ApiResponse<Map<String, Integer>> change(@PathVariable("operation") String operation,
            @RequestBody LinkChangeDTO req) {
        return ApiResponse.ok(service.change(req.linkIds(), operation, req.groupId(), req.status()));
    }
}
