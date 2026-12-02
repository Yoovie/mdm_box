package io.mdmbox.common;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.BAD_REQUEST)
public class ApiException extends RuntimeException {

    public ApiException(String message) {
        super(message);
    }

    public static ApiException notFound(String what) {
        return new ApiException("Не найдено: " + what);
    }

    public static ApiException conflict(String what) {
        return new Conflict("Конфликт: " + what);
    }

    @ResponseStatus(HttpStatus.CONFLICT)
    public static class Conflict extends ApiException {
        private Conflict(String message) {
            super(message);
        }
    }
}
