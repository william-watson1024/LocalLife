package com.locallife.common.api;

public enum ResultCode {
    SUCCESS(0, "ok"),
    PARAM_ERROR(400, "param error"),
    UNAUTHORIZED(401, "unauthorized"),
    FORBIDDEN(403, "forbidden"),
    NOT_FOUND(404, "not found"),
    METHOD_NOT_ALLOWED(405, "method not allowed"),
    CAPTCHA_REQUIRED(428, "captcha required"),
    TOO_MANY_REQUESTS(429, "too many requests"),

    BIZ_ERROR(1000, "business error"),
    /** 登录凭据错误：不能复用 401，否则前端会把「密码错」当成「会话过期」并清掉本地 token。 */
    LOGIN_FAILED(1001, "login failed"),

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