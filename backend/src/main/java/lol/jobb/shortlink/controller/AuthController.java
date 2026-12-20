package lol.jobb.shortlink.controller;

import jakarta.servlet.http.HttpServletRequest;
import lol.jobb.shortlink.auth.Actor;
import lol.jobb.shortlink.auth.GithubOAuthService;
import lol.jobb.shortlink.auth.Tokens;
import lol.jobb.shortlink.common.ApiResponse;
import lol.jobb.shortlink.service.IAccountService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Map;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final Tokens tokens;
    private final IAccountService accounts;
    private final GithubOAuthService github;

    @GetMapping("/csrf")
    public Object csrf(CsrfToken token) {
        return ApiResponse.ok(Map.of("token", token.getToken(), "headerName", token.getHeaderName()));
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody Map<String, String> input, HttpServletRequest request) {
        long id = accounts.authenticate(input.get("username"), input.get("password"), request.getRemoteAddr());
        return ResponseEntity.ok().header("Set-Cookie", cookie(tokens.issue(id), 604800))
                .body(ApiResponse.ok(Map.of("authenticated", true)));
    }

    @GetMapping("/github/status")
    public Object githubStatus() {
        return ApiResponse.ok(Map.of("enabled", github.enabled()));
    }

    @GetMapping("/github")
    public ResponseEntity<Void> github(HttpServletRequest request) {
        var auth = github.authorizationUrl(currentActor(request) != null);
        return ResponseEntity.status(302).header("Location", auth.url())
                .header("Set-Cookie", oauthStateCookie(auth.state(), 300)).build();
    }

    @GetMapping("/github/callback")
    public ResponseEntity<Void> githubCallback(@RequestParam(required = false) String code,
            @RequestParam(required = false) String state, HttpServletRequest request) {
        try {
            Actor actor = currentActor(request);
            var result = github.callback(code, state, oauthState(request), actor == null ? null : actor.userId());
            var response = ResponseEntity.status(302).header("Location", "/#workspace")
                    .header("Set-Cookie", oauthStateCookie("", 0));
            if (actor == null) {
                response.header("Set-Cookie", cookie(tokens.issue(result.userId()), 604800));
            }
            return response.build();
        } catch (Exception e) {
            String message = e instanceof RuntimeException && e.getMessage() != null ? e.getMessage() : "GitHub 登录失败";
            return ResponseEntity.status(302).header("Location", "/#workspace")
                    .header("Set-Cookie", oauthStateCookie("", 0)).build();
        }
    }

    @GetMapping("/me")
    public Object me() {
        return ApiResponse.ok(accounts.currentProfile());
    }

    @PostMapping("/password")
    public ResponseEntity<?> password(@RequestBody Map<String, String> input) {
        var actor = Actor.current();
        accounts.changePassword(actor.userId(), input.get("currentPassword"), input.get("newPassword"));
        return ResponseEntity.noContent().header("Set-Cookie", cookie("", 0)).build();
    }

    @PostMapping("/logout")
    public ResponseEntity<?> logout() {
        tokens.revoke(Actor.current());
        return ResponseEntity.noContent().header("Set-Cookie", cookie("", 0)).build();
    }

    private String cookie(String value, long seconds) {
        return ResponseCookie.from("__Host-jobb_session", value).httpOnly(true).secure(true).sameSite("Lax")
                .path("/").maxAge(seconds).build().toString();
    }

    private String oauthStateCookie(String value, long seconds) {
        return ResponseCookie.from("__Host-jobb_github_state", value).httpOnly(true).secure(true)
                .sameSite("Lax").path("/").maxAge(seconds).build().toString();
    }

    private String oauthState(HttpServletRequest request) {
        if (request.getCookies() == null) return null;
        for (var cookie : request.getCookies()) {
            if ("__Host-jobb_github_state".equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }

    private Actor currentActor(HttpServletRequest request) {
        if (request.getCookies() == null) return null;
        for (var cookie : request.getCookies()) {
            if ("__Host-jobb_session".equals(cookie.getName())) {
                try {
                    return tokens.verify(cookie.getValue());
                } catch (Exception ignored) {
                    return null;
                }
            }
        }
        return null;
    }
}
