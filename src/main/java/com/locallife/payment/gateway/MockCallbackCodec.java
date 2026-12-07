package com.locallife.payment.gateway;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.payment.PaymentOrder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Mock 渠道的回调报文编解码。
 * <p>
 * 只负责 JSON 与 {@link CallbackMessage} / 回调请求体之间的转换，验签与业务状态不在这里。
 * 报文格式错误统一翻译成参数错误，让调用方按「渠道回调参数不对」处理。
 */
@Component
@RequiredArgsConstructor
public class MockCallbackCodec {

    private final ObjectMapper objectMapper;

    /** 验签之后才解析报文；解析失败一律按参数错误回给调用方。 */
    public CallbackMessage parse(String body) {
        try {
            Map<String, Object> raw = objectMapper.readValue(body, new TypeReference<>() {
            });
            return new CallbackMessage(
                    String.valueOf(raw.get("orderNo")),
                    String.valueOf(raw.get("channelTradeNo")),
                    new BigDecimal(String.valueOf(raw.get("amount"))),
                    LocalDateTime.parse(String.valueOf(raw.get("paidAt"))));
        } catch (Exception e) {
            throw new BizException(ResultCode.PARAM_ERROR, "回调报文格式错误");
        }
    }

    /** 按渠道回调的字段顺序拼出报文，签名由调用方加。 */
    public String bodyFor(PaymentOrder order, String channelTradeNo) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderNo", order.orderNo());
        payload.put("channelTradeNo", channelTradeNo);
        payload.put("amount", order.payAmount().toPlainString());
        payload.put("paidAt", LocalDateTime.now().toString());
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("序列化 mock 回调失败", e);
        }
    }
}
