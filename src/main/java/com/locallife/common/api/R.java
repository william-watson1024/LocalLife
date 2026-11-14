package com.locallife.common.api;

import lombok.Data;
import org.slf4j.MDC;

@Data
public class R<T> {
    private int code;
    private String message;
    private T data;
    private String traceId;

    public static <T> R<T> ok() { return build(0, "ok", null); }
    public static <T> R<T> ok(T data) { return build(0, "ok", data); }
    public static <T> R<T> fail(ResultCode rc) { return build(rc.getCode(), rc.getMessage(), null); }
    public static <T> R<T> fail(ResultCode rc, String msg) { return build(rc.getCode(), msg, null); }
    public static <T> R<T> fail(int code, String msg) { return build(code, msg, null); }

    private static <T> R<T> build(int code, String message, T data) {
        R<T> r = new R<>();
        r.code = code;
        r.message = message;
        r.data = data;
        r.traceId = MDC.get("traceId");
        return r;
    }
}