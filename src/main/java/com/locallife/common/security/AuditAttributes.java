package com.locallife.common.security;

/**
 * 审计失败判定的请求属性名。
 * <p>
 * 本项目业务异常统一由 {@code GlobalExceptionHandler} 转成 HTTP 200 + 响应体 code，
 * 所以拦截器 afterCompletion 看不到异常、HTTP 状态也是 200。异常处理器在写响应前把
 * 「业务码 + 错误信息」放进 request attribute，审计拦截器再据此把这类请求记为失败；
 * 两处共用同一组常量，避免字符串写错导致失败行静默丢失。
 */
public final class AuditAttributes {

    /** 业务码：0 成功；非 0（401/403/400/1000/500…）都算业务失败。 */
    public static final String BIZ_CODE = "audit.bizCode";

    /** 业务异常的可读信息，优先于 afterCompletion 收到的异常 message。 */
    public static final String ERROR_MESSAGE = "audit.errorMessage";

    private AuditAttributes() {}
}
