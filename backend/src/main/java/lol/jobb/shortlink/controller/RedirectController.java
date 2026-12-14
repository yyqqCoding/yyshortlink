package lol.jobb.shortlink.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lol.jobb.shortlink.common.KeyDigest;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.mq.AccessEvent;
import lol.jobb.shortlink.mq.AccessPublisher;
import lol.jobb.shortlink.redirect.RedirectCache;
import lol.jobb.shortlink.service.IKeyService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import org.springframework.core.io.ClassPathResource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

@RequiredArgsConstructor
@RestController
public class RedirectController {
    private final RedirectCache cache;
    private final AccessPublisher publisher;
    private final IKeyService limits;

    @RequestMapping(value = "/{code:[A-Za-z0-9]{8}}", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<String> redirect(@PathVariable("code") String code, HttpServletRequest req,
            HttpServletResponse res) throws IOException {
        try {
            limits.limit("redirect:" + HexFormat.of().formatHex(KeyDigest.hash(req.getRemoteAddr())), 300, 1);
        } catch (Problem e) {
            throw e;
        } catch (Exception ignored) {
        }
        var link = cache.find(code);
        if (link == null || !link.getEffectiveStatus().equals("ACTIVE")) {
            String page = new ClassPathResource("link-unavailable.html").getContentAsString(StandardCharsets.UTF_8);
            return ResponseEntity.status(404).cacheControl(CacheControl.noStore())
                    .header("Content-Type", "text/html;charset=UTF-8")
                    .body(page);
        }
        if (req.getMethod().equals("GET")) {
            String visitor = null;
            if (req.getCookies() != null) {
                for (var c : req.getCookies()) {
                    if (c.getName().equals("__Host-jobb_visitor")) {
                        try {
                            visitor = UUID.fromString(c.getValue()).toString();
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
            if (visitor == null) {
                visitor = UUID.randomUUID().toString();
                res.addHeader("Set-Cookie", ResponseCookie.from("__Host-jobb_visitor", visitor).secure(true)
                        .httpOnly(true).sameSite("Lax").path("/").maxAge(Duration.ofDays(365)).build().toString());
            }
            publisher.publish(new AccessEvent(1, UUID.randomUUID().toString(), link.getId(), visitor,
                    truncate(req.getHeader("User-Agent"), 1024), truncate(req.getHeader("Referer"), 4096),
                    Instant.now()));
        }
        return ResponseEntity.status(302).cacheControl(CacheControl.noStore())
                .location(java.net.URI.create(link.getTargetUrl())).build();
    }

    private String truncate(String s, int max) {
        return s == null ? "" : s.substring(0, Math.min(s.length(), max));
    }
}
