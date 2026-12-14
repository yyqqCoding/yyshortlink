package lol.jobb.shortlink.common;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(Problem.class)
    ResponseEntity<?> problem(Problem e) {
        return ResponseEntity.status(e.status).body(ApiResponse.error(e.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class, java.time.DateTimeException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.bind.MissingServletRequestParameterException.class,
            MethodArgumentNotValidException.class})
    ResponseEntity<?> invalid(Exception e) {
        return ResponseEntity.badRequest().body(ApiResponse.error("请求参数不合法"));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<?> duplicate(Exception e) {
        return ResponseEntity.status(409).body(ApiResponse.error("名称重复或操作冲突，请刷新后重试"));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<?> database(Exception e) {
        return ResponseEntity.status(503).body(ApiResponse.error("数据服务暂不可用"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> unknown(Exception e) {
        org.slf4j.LoggerFactory.getLogger(getClass()).error("Request failed ({})", e.getClass().getSimpleName());
        return ResponseEntity.internalServerError().body(ApiResponse.error("服务暂时不可用"));
    }
}
