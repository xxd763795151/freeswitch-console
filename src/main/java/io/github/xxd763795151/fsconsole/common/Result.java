package io.github.xxd763795151.fsconsole.common;

/**
 * 统一响应结构。HTTP 状态码表达成功/失败类别，code 为业务错误码（0 表示成功）。
 */
public record Result<T>(int code, String message, T data) {

    public static <T> Result<T> ok(T data) {
        return new Result<>(0, "OK", data);
    }

    public static Result<Void> ok() {
        return new Result<>(0, "OK", null);
    }

    public static <T> Result<T> fail(int code, String message, T data) {
        return new Result<>(code, message, data);
    }
}
