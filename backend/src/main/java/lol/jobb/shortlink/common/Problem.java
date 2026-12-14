package lol.jobb.shortlink.common;

import org.springframework.http.HttpStatus;

public class Problem extends RuntimeException {
    public final HttpStatus status;

    public Problem(int status, String message) {
        super(message);
        this.status = HttpStatus.valueOf(status);
    }

    public static Problem missing() {
        return new Problem(404, "资源不存在");
    }

    public static void require(boolean ok, String message) {
        if (!ok) {
            throw new Problem(400, message);
        }
    }
}
