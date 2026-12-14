package lol.jobb.shortlink.auth;

import lol.jobb.shortlink.common.Problem;
import org.springframework.security.core.context.SecurityContextHolder;

public record Actor(long userId, String authType, boolean writable, String jti, java.time.Instant expires) {

    public static Actor current() {
        var a = SecurityContextHolder.getContext().getAuthentication();
        if (a == null || !(a.getPrincipal() instanceof Actor x)) {
            throw new Problem(401, "请先登录");
        }
        return x;
    }

    public void write() {
        if (!writable) {
            throw new Problem(403, "当前 API Key 仅有只读权限");
        }
    }
}
