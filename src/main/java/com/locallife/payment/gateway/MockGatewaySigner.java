package com.locallife.payment.gateway;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

/**
 * Mock 渠道的签名与防重放校验。
 * <p>
 * 签名是 {@code HMAC-SHA256(secret, timestamp + "." + body)}，时间戳放在 header 里，
 * 超过窗口直接拒——防止报文被截下来重放。这部分与「假支付渠道的业务状态」无关，
 * 单独拆出来，{@link MockPaymentGateway} 只负责组合各协作者。
 */
@Component
public class MockGatewaySigner {

    public static final String HEADER_TIMESTAMP = "X-Pay-Timestamp";
    public static final String HEADER_SIGNATURE = "X-Pay-Signature";

    private final String secret;
    private final long windowSeconds;

    public MockGatewaySigner(@Value("${payment.mock-secret}") String secret,
                             @Value("${payment.callback-window-seconds:300}") long windowSeconds) {
        this.secret = secret;
        this.windowSeconds = windowSeconds;
    }

    /** 校验时间戳与签名；通过后返回报文时间戳，供调用方继续处理。 */
    public long verify(String body, Map<String, String> headers) {
        String timestamp = header(headers, HEADER_TIMESTAMP);
        String signature = header(headers, HEADER_SIGNATURE);
        if (timestamp == null || signature == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少签名头");
        }
        long epochMillis = parseAndCheckTimestamp(timestamp);
        verifySignature(signature, body, epochMillis);
        return epochMillis;
    }

    /** 计算签名，测试里手改报文时也要用它重新签。 */
    public String sign(String body, long timestamp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("计算回调签名失败", e);
        }
    }

    /** 时间戳必须是毫秒数，且落在防重放窗口内，最后原样返回用于验签。 */
    private long parseAndCheckTimestamp(String timestamp) {
        long epochMillis;
        try {
            epochMillis = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new BizException(ResultCode.PARAM_ERROR, "时间戳格式错误");
        }
        if (Math.abs(System.currentTimeMillis() - epochMillis) / 1000 > windowSeconds) {
            throw new BizException(ResultCode.PARAM_ERROR, "签名已过期");
        }
        return epochMillis;
    }

    /** 用请求里的原文和头部签名比对：常量时间比较，避免按字节提前返回。 */
    private void verifySignature(String signature, String body, long epochMillis) {
        if (!MessageDigest.isEqual(signature.getBytes(StandardCharsets.UTF_8),
                sign(body, epochMillis).getBytes(StandardCharsets.UTF_8))) {
            throw new BizException(ResultCode.PARAM_ERROR, "验签失败");
        }
    }

    private String header(Map<String, String> headers, String name) {
        if (headers == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
