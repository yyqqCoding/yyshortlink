package lol.jobb.shortlink.auth;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lol.jobb.shortlink.common.Problem;
import lol.jobb.shortlink.mapper.AccountMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** GitHub OAuth 2.0 flow. Tokens never reach the browser; only our normal session cookie is issued. */
@Service
public class GithubOAuthService {
    private static final String PROVIDER = "GITHUB";
    private static final String STATE_PREFIX = "oauth:github:state:";
    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final boolean enabled;
    private final StringRedisTemplate redis;
    private final AccountMapper accounts;
    private final ObjectMapper json;
    private final RestClient http;
    private final SecureRandom random = new SecureRandom();

    public GithubOAuthService(
            @Value("${shortlink.github.enabled:false}") boolean enabled,
            @Value("${shortlink.github.client-id:}") String clientId,
            @Value("${shortlink.github.client-secret:}") String clientSecret,
            @Value("${shortlink.github.redirect-uri:https://jobb.lol/api/auth/github/callback}") String redirectUri,
            StringRedisTemplate redis, AccountMapper accounts, ObjectMapper json, RestClient.Builder builder) {
        this.enabled = enabled && !clientId.isBlank() && !clientSecret.isBlank();
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.redirectUri = redirectUri;
        this.redis = redis;
        this.accounts = accounts;
        this.json = json;
        this.http = builder.build();
    }

    public boolean enabled() {
        return enabled;
    }

    public AuthorizationRequest authorizationUrl(boolean binding) {
        if (!enabled) {
            throw new Problem(503, "GitHub 登录尚未配置");
        }
        String state = randomToken();
        redis.opsForValue().set(STATE_PREFIX + state, binding ? "bind" : "login", Duration.ofMinutes(5));
        String url = "https://github.com/login/oauth/authorize?client_id=" + encode(clientId)
                + "&redirect_uri=" + encode(redirectUri)
                + "&scope=" + encode("read:user user:email")
                + "&state=" + encode(state);
        return new AuthorizationRequest(url, state);
    }

    @Transactional
    public LoginResult callback(String code, String state, String expectedState, Long bindingUserId) {
        if (!enabled) {
            throw new Problem(503, "GitHub 登录尚未配置");
        }
        if (code == null || code.isBlank() || state == null || state.isBlank()
                || expectedState == null || !java.security.MessageDigest.isEqual(
                        state.getBytes(StandardCharsets.UTF_8), expectedState.getBytes(StandardCharsets.UTF_8))) {
            throw new Problem(400, "GitHub 回调参数不完整");
        }
        String mode = redis.opsForValue().getAndDelete(STATE_PREFIX + state);
        if (mode == null) {
            throw new Problem(400, "GitHub 登录状态已失效，请重新操作");
        }
        if ("bind".equals(mode) && bindingUserId == null) {
            throw new Problem(401, "绑定 GitHub 前请先登录");
        }
        String accessToken = exchange(code);
        Map<String, Object> profile = profile(accessToken);
        String subject = String.valueOf(profile.get("id"));
        if (subject.isBlank() || "null".equals(subject)) {
            throw new Problem(502, "GitHub 返回的身份信息无效");
        }
        String nickname = firstText(profile.get("name"), profile.get("login"), "GitHub 用户");
        String avatar = text(profile.get("avatar_url"));
        String email = email(profile, accessToken);
        Long userId = accounts.findUserIdByIdentity(PROVIDER, subject);
        if ("bind".equals(mode)) {
            if (!accounts.active(bindingUserId)) {
                throw new Problem(403, "当前用户不可用");
            }
            if (userId != null && !userId.equals(bindingUserId)) {
                throw new Problem(409, "该 GitHub 账号已绑定其他用户");
            }
            accounts.bindIdentity(bindingUserId, PROVIDER, subject);
            accounts.syncProfile(bindingUserId, nickname, avatar, email);
            accounts.recordLogin(bindingUserId);
            return new LoginResult(bindingUserId, true);
        }
        if (userId == null) {
            throw new Problem(403, "该 GitHub 账号尚未绑定，请先使用管理员账号登录后绑定");
        }
        if (!accounts.active(userId) || !userId.equals(accounts.adminUserId())) {
            throw new Problem(403, "该 GitHub 账号没有工作台访问权限");
        }
        accounts.syncProfile(userId, nickname, avatar, email);
        accounts.recordLogin(userId);
        return new LoginResult(userId, false);
    }

    private String exchange(String code) {
        Map<String, String> request = Map.of("client_id", clientId, "client_secret", clientSecret,
                "code", code, "redirect_uri", redirectUri);
        Map<String, Object> token = http.post().uri("https://github.com/login/oauth/access_token")
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                .body(request).retrieve().body(new ParameterizedTypeReference<>() {});
        if (token == null || token.get("access_token") == null) {
            throw new Problem(502, "GitHub 授权失败");
        }
        return String.valueOf(token.get("access_token"));
    }

    private Map<String, Object> profile(String accessToken) {
        try {
            var response = http.get().uri("https://api.github.com/user")
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/vnd.github+json")
                    .retrieve().body(String.class);
            return json.readValue(response, new TypeReference<>() {});
        } catch (Exception e) {
            throw new Problem(502, "无法读取 GitHub 账号信息");
        }
    }

    private String email(Map<String, Object> profile, String accessToken) {
        String direct = text(profile.get("email"));
        if (!direct.isBlank()) return direct;
        try {
            var response = http.get().uri("https://api.github.com/user/emails")
                    .header("Authorization", "Bearer " + accessToken)
                    .header("Accept", "application/vnd.github+json")
                    .retrieve().body(String.class);
            List<Map<String, Object>> emails = json.readValue(response, new TypeReference<>() {});
            return emails.stream().filter(x -> Boolean.TRUE.equals(x.get("primary")) && Boolean.TRUE.equals(x.get("verified")))
                    .map(x -> text(x.get("email"))).filter(x -> !x.isBlank()).findFirst()
                    .orElseGet(() -> emails.stream().map(x -> text(x.get("email"))).filter(x -> !x.isBlank()).findFirst().orElse(""));
        } catch (Exception ignored) {
            return "";
        }
    }


    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String firstText(Object... values) {
        for (Object value : values) {
            String text = text(value);
            if (!text.isBlank()) return text;
        }
        return "GitHub 用户";
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    public record AuthorizationRequest(String url, String state) {}
    public record LoginResult(long userId, boolean bound) {}
}
