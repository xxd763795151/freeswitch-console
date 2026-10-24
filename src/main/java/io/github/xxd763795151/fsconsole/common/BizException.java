package io.github.xxd763795151.fsconsole.common;

import org.springframework.http.HttpStatus;

/**
 * 业务异常。status 决定 HTTP 状态码，data 可携带额外信息（例如需要二次确认的命令详情）。
 */
public class BizException extends RuntimeException {

    private final HttpStatus status;
    private final int code;
    private final transient Object data;

    public BizException(HttpStatus status, String message) {
        this(status, status.value(), message, null);
    }

    public BizException(HttpStatus status, int code, String message, Object data) {
        super(message);
        this.status = status;
        this.code = code;
        this.data = data;
    }

    public static BizException badRequest(String message) {
        return new BizException(HttpStatus.BAD_REQUEST, message);
    }

    public static BizException notFound(String message) {
        return new BizException(HttpStatus.NOT_FOUND, message);
    }

    public static BizException forbidden(String message) {
        return new BizException(HttpStatus.FORBIDDEN, message);
    }

    public static BizException conflict(String message) {
        return new BizException(HttpStatus.CONFLICT, message);
    }

    public HttpStatus getStatus() {
        return status;
    }

    public int getCode() {
        return code;
    }

    public Object getData() {
        return data;
    }
}
