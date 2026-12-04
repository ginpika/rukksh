package cc.ginpika.rukksh.web.advice;

import cc.ginpika.rukksh.shared.error.DomainException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.apache.catalina.connector.ClientAbortException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.server.ResponseStatusException;

/**
 * Translates domain and transport exceptions into consistent HTTP error payloads across REST controllers.
 */
@RestControllerAdvice
public class WebExceptionAdvice {

    private static final Logger log = LoggerFactory.getLogger(WebExceptionAdvice.class);

    @ExceptionHandler(DomainException.class)
    public ResponseEntity<Map<String, String>> handleDomain(DomainException error) {
        String message = error.getMessage() == null || error.getMessage().isBlank()
                ? "请求失败" : error.getMessage();
        return ResponseEntity.status(error.statusCode()).body(Map.of("message", message));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> handleResponseStatus(ResponseStatusException error) {
        String message = error.getReason() == null || error.getReason().isBlank()
                ? "请求失败" : error.getReason();
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", message));
    }

    @ExceptionHandler({ClientAbortException.class, AsyncRequestNotUsableException.class})
    public void handleUnavailableResponse(IOException error) {
        log.debug("客户端响应连接不可写：{}", error.getMessage());
    }

    @ExceptionHandler(IOException.class)
    public ResponseEntity<Map<String, String>> handleIo(IOException error, HttpServletResponse response) {
        log.error("处理 HTTP 请求时发生 I/O 错误", error);
        if (response.isCommitted()) {
            return null;
        }
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_JSON).body(Map.of("message", "请求处理失败"));
    }
}
