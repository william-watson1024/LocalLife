package com.locallife.payment.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.payment.PaymentOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 回调报文编解码样例：金额精度、时间格式、坏报文一律转参数错误。
 * <p>
 * 报文由外部渠道给，这里写错一个字段，线上就是「支付成功、回调 500」。
 */
class MockCallbackCodecTest {

    private final MockCallbackCodec codec = new MockCallbackCodec(new ObjectMapper());

    private static PaymentOrder order(String amount) {
        return new PaymentOrder("2026120812345678901234567890001", 7L, new BigDecimal(amount),
                LocalDateTime.now().plusMinutes(15));
    }

    @Test
    void bodyRoundTripsThroughParse() {
        CallbackMessage message = codec.parse(codec.bodyFor(order("12.30"), "MOCK-TRADE-1"));
        assertEquals("2026120812345678901234567890001", message.orderNo());
        assertEquals("MOCK-TRADE-1", message.channelTradeNo());
        assertEquals(new BigDecimal("12.30"), message.amount());
        assertNotNull(message.paidAt());
    }

    @Test
    @DisplayName("金额按报文原样的 scale 还原，不能丢两位小数")
    void amountScaleIsPreserved() {
        assertEquals(new BigDecimal("0.01"), codec.parse(codec.bodyFor(order("0.01"), "t")).amount());
        assertEquals(new BigDecimal("99999999.99"),
                codec.parse(codec.bodyFor(order("99999999.99"), "t")).amount());
    }

    @Test
    void malformedJsonRejected() {
        BizException e = assertThrows(BizException.class, () -> codec.parse("not-json"));
        assertEquals(ResultCode.PARAM_ERROR.getCode(), e.getCode());
        assertEquals("回调报文格式错误", e.getMessage());
    }

    @Test
    void missingAmountRejected() {
        String body = "{\"orderNo\":\"o1\",\"channelTradeNo\":\"t1\",\"paidAt\":\"2026-12-08T10:00:00\"}";
        assertThrows(BizException.class, () -> codec.parse(body));
    }

    @Test
    void missingPaidAtRejected() {
        String body = "{\"orderNo\":\"o1\",\"channelTradeNo\":\"t1\",\"amount\":\"1.00\"}";
        assertThrows(BizException.class, () -> codec.parse(body));
    }

    @Test
    void nonNumericAmountRejected() {
        String body = "{\"orderNo\":\"o1\",\"channelTradeNo\":\"t1\",\"amount\":\"abc\","
                + "\"paidAt\":\"2026-12-08T10:00:00\"}";
        assertThrows(BizException.class, () -> codec.parse(body));
    }

    @Test
    @DisplayName("渠道多给字段不影响解析，只取我们认识的四个")
    void extraFieldsIgnored() {
        String body = "{\"orderNo\":\"o1\",\"channelTradeNo\":\"t1\",\"amount\":\"1.00\","
                + "\"paidAt\":\"2026-12-08T10:00:00\",\"sign\":\"ignored\"}";
        CallbackMessage message = codec.parse(body);
        assertEquals("o1", message.orderNo());
        assertEquals(new BigDecimal("1.00"), message.amount());
    }
}
