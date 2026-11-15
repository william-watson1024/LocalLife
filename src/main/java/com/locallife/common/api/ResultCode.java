package com.locallife.common.api;

public enum ResultCode {
    SUCCESS(0, "ok"),
    PARAM_ERROR(400, "param error"),
    UNAUTHORIZED(401, "unauthorized"),
    FORBIDDEN(403, "forbidden"),
    NOT_FOUND(404, "not found"),
    CAPTCHA_REQUIRED(428, "captcha required"),
    TOO_MANY_REQUESTS(429, "too many requests"),

    BIZ_ERROR(1000, "business error"),
    SYSTEM_ERROR(500, "system error");

    private final int code;
    private final String message;

    ResultCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int getCode() { return code; }
    public String getMessage() { return message; }
}