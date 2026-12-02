package io.mdmbox.common;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

@ResponseStatus(HttpStatus.BAD_REQUEST)
public class ApiException extends RuntimeException {

    public ApiException(String message) {
        super(message);
    }

    public static ApiException notFound(String what) {
        return new NotFound("Не найдено: " + what);
    }

    public static ApiException conflict(String what) {
        return new Conflict("Конфликт: " + what);
    }

    public static ApiException unprocessable(String what) {
        return new Unprocessable(what);
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    public static class NotFound extends ApiException {
        private NotFound(String message) {
            super(message);
        }
    }

    @ResponseStatus(HttpStatus.CONFLICT)
    public static class Conflict extends ApiException {
        private Conflict(String message) {
            super(message);
        }
    }

    @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
    public static class Unprocessable extends ApiException {
        private Unprocessable(String message) {
            super(message);
        }
    }
}
