package lol.jobb.shortlink.controller;

import lol.jobb.shortlink.common.ApiResponse;
import lol.jobb.shortlink.domain.dto.KeyCreateDTO;
import lol.jobb.shortlink.service.IKeyService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/api-keys")
public class KeyController {
    private final IKeyService service;

    @GetMapping
    public Object list(@RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return ApiResponse.ok(service.list(page, pageSize));
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody KeyCreateDTO req) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(ApiResponse.ok(service
                .create(req.name(), req.permission() == null ? "READ_ONLY" : req.permission(), req.expireAt())));
    }

    @PostMapping("/{id}/revoke")
    public Object revoke(@PathVariable("id") long id) {
        service.revoke(id);
        return ApiResponse.ok();
    }
}
