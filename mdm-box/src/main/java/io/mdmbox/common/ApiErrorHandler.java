package io.mdmbox.common;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Единый JSON-ответ для отсутствующих HTTP-маршрутов вместо стандартного
 * Spring "No static resource ...".
 */
@RestControllerAdvice
public class ApiErrorHandler {

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNoResource(NoResourceFoundException exception,
                                                                HttpServletRequest request) {
        String path = request.getRequestURI();
        String message = path != null && path.startsWith("/api/")
                ? "API-метод не найден: " + path
                        + ". Возможно, бэкенд запущен в старой версии — обновите и перезапустите его."
                : "Ресурс не найден: " + path;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", OffsetDateTime.now());
        body.put("status", HttpStatus.NOT_FOUND.value());
        body.put("error", HttpStatus.NOT_FOUND.getReasonPhrase());
        body.put("message", message);
        body.put("path", path);
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(body);
    }
}
