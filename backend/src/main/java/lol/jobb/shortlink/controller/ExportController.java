package lol.jobb.shortlink.controller;

import lol.jobb.shortlink.common.ApiResponse;
import lol.jobb.shortlink.service.IExportService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/exports")
public class ExportController {
    private final IExportService service;

    @PostMapping
    public ResponseEntity<?> create(@RequestBody Map<String, Object> req) {
        return ResponseEntity.accepted().body(ApiResponse.ok(service.create(req)));
    }

    @GetMapping
    public Object list(@RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "pageSize", defaultValue = "20") int pageSize) {
        return ApiResponse.ok(service.list(page, pageSize));
    }

    @GetMapping("/{id}")
    public Object status(@PathVariable("id") long id) {
        return ApiResponse.ok(service.status(id));
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<?> download(@PathVariable("id") long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Content-Disposition", "attachment; filename=jobb-export-" + id + ".xlsx")
                .contentType(MediaType
                        .parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(new FileSystemResource(service.download(id)));
    }
}
