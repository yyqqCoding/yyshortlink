package lol.jobb.shortlink.common;

public record ApiResponse<T>(boolean success, T data, String message) {

    public static <T> ApiResponse<T> ok(T d) {
        return new ApiResponse<>(true, d, "OK");
    }

    public static ApiResponse<Void> ok() {
        return ok(null);
    }

    public static ApiResponse<Void> error(String m) {
        return new ApiResponse<>(false, null, m);
    }
}
