package com.locallife.auth;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import jakarta.servlet.http.HttpServletRequest;

import java.util.function.Function;

/**
 * Authorization: Bearer 头的公共前置步骤：取 token、交给对应身份的验签方法、失败统一转 401。
 * <p>
 * C 端和商户端拦截器只在「用哪个 parse、错误文案」上不同，取头与验签失败的语义必须一致：
 * 缺头/格式不对和「token 坏了」是两种不同的 401 文案，且验签异常不能泄漏给上层。
 * 解析器由调用方传入，本类不依赖任何具体身份。
 */
public final class BearerTokenParser {

    private static final String BEARER_PREFIX = "Bearer ";

    private BearerTokenParser() {
    }

    /**
     * 从请求头取 Bearer token 并验签。
     *
     * @param missingMessage 没有 Authorization 头或不是 Bearer 格式时的 401 文案
     * @param invalidMessage 验签/解析失败（过期、伪造、另一个身份的 token）时的 401 文案
     * @param parser         对应身份的验签方法，如 {@link JwtUtil#parse} / {@link JwtUtil#parseMerchant}
     */
    public static <T> T parse(HttpServletRequest req, String missingMessage, String invalidMessage,
                              Function<String, T> parser) {
        String header = req.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            throw new BizException(ResultCode.UNAUTHORIZED, missingMessage);
        }
        try {
            return parser.apply(header.substring(BEARER_PREFIX.length()).trim());
        } catch (Exception e) {
            throw new BizException(ResultCode.UNAUTHORIZED, invalidMessage);
        }
    }
}
