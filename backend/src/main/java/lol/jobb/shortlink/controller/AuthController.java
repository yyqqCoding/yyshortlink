package lol.jobb.shortlink.controller;

import jakarta.servlet.http.HttpServletRequest;
import lol.jobb.shortlink.auth.Actor;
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

import java.util.Map;

@RequiredArgsConstructor
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final Tokens tokens;
    private final IAccountService accounts;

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
}
