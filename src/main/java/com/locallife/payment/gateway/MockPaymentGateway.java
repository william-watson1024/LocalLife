package com.locallife.payment.gateway;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.payment.PaymentOrder;
import com.locallife.payment.entity.PaymentRecord;
import com.locallife.payment.entity.PaymentRefund;
import com.locallife.payment.mapper.PaymentRecordMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 假支付渠道。
 * <p>
 * 它存在的意义不是「省掉对接」，而是让支付与退款的逻辑（验签、幂等、状态分支、失败重试）
 * 在本地就能被真实执行一遍。接微信/支付宝时是新增一个 {@link PaymentGateway} 实现，
 * 这里一行都不用改。
 * <p>
 * 签名：{@code HMAC-SHA256(secret, timestamp + "." + body)}，
 * 时间戳放在 header 里，超过窗口直接拒——防止报文被截下来重放。
 */
@Slf4j
@Component
public class MockPaymentGateway implements PaymentGateway {

    public static final String CHANNEL = "MOCK";
    public static final String HEADER_TIMESTAMP = "X-Pay-Timestamp";
    public static final String HEADER_SIGNATURE = "X-Pay-Signature";

    /** 退款的故障档位，只在测试和手工演练里切换 */
    public enum Mode {
        /** 正常：退款立刻成功 */
        OK,
        /** 渠道一直拒绝 */
        FAIL,
        /** 第一次超时（钱其实退出去了），查一次就能查到成功 */
        TIMEOUT_ONCE,
        /** 一直处理中：用来验证查询退避和「转人工」 */
        PROCESSING_ALWAYS
    }

    private final ObjectMapper objectMapper;
    private final PaymentRecordMapper recordMapper;
    private final String secret;
    private final long windowSeconds;

    private volatile Mode mode = Mode.OK;
    /** 已经"真实退成功"的退款单，queryRefund 查的就是它 */
    private final Map<Long, Boolean> refunded = new ConcurrentHashMap<>();
    /** 按退款单统计「发起退款」被调用了几次，测试用它断言不会重复退 */
    private final Map<Long, AtomicInteger> callsById = new ConcurrentHashMap<>();
    private final AtomicInteger refundCalls = new AtomicInteger();
    /** 测试用：让账单下载直接失败 */
    private volatile boolean billFailure = false;

    public MockPaymentGateway(ObjectMapper objectMapper,
                              PaymentRecordMapper recordMapper,
                              @Value("${payment.mock-secret}") String secret,
                              @Value("${payment.callback-window-seconds:300}") long windowSeconds) {
        this.objectMapper = objectMapper;
        this.recordMapper = recordMapper;
        this.secret = secret;
        this.windowSeconds = windowSeconds;
    }

    @Override
    public String channel() {
        return CHANNEL;
    }

    @Override
    public PrepayResult prepay(PaymentOrder order) {
        return new PrepayResult(CHANNEL, "/pay/" + order.orderNo(), order.payDeadline());
    }

    @Override
    public CallbackMessage parseAndVerify(String body, Map<String, String> headers) {
        String timestamp = header(headers, HEADER_TIMESTAMP);
        String signature = header(headers, HEADER_SIGNATURE);
        if (timestamp == null || signature == null) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少签名头");
        }

        long epochMillis = parseAndCheckTimestamp(timestamp);
        verifySignature(signature, body, epochMillis);
        return parseCallbackBody(body);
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

    /** 验签之后才解析报文，解析失败一律按参数错误回给调用方。 */
    private CallbackMessage parseCallbackBody(String body) {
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

    @Override
    public RefundResult refund(PaymentRefund refund) {
        refundCalls.incrementAndGet();
        callsById.computeIfAbsent(refund.getId(), k -> new AtomicInteger()).incrementAndGet();
        if (mode == Mode.FAIL) {
            return RefundResult.failed("mock 渠道：退款失败");
        }
        if (mode == Mode.PROCESSING_ALWAYS) {
            // 钱其实退成功了，但渠道就是不给结论
            refunded.putIfAbsent(refund.getId(), Boolean.TRUE);
            return RefundResult.processing(channelRefundNo(refund), "mock 渠道：处理中");
        }
        boolean first = refunded.putIfAbsent(refund.getId(), Boolean.TRUE) == null;
        if (mode == Mode.TIMEOUT_ONCE && first) {
            // 钱其实退出去了，但这次响应丢在路上
            return RefundResult.processing(channelRefundNo(refund), "mock 渠道：响应超时");
        }
        return RefundResult.success(channelRefundNo(refund));
    }

    @Override
    public RefundResult queryRefund(PaymentRefund refund) {
        if (mode == Mode.FAIL) {
            return RefundResult.failed("mock 渠道：退款失败");
        }
        if (mode == Mode.PROCESSING_ALWAYS) {
            return RefundResult.processing(channelRefundNo(refund), "mock 渠道：处理中");
        }
        return refunded.containsKey(refund.getId())
                ? RefundResult.success(channelRefundNo(refund))
                : RefundResult.failed("mock 渠道：查不到这笔退款");
    }

    /**
     * 伪造渠道账单：把本地当天入账的流水原样镜像一份，所以正常情况下对账是「零差异」。
     * <p>
     * 这是刻意的——差异应该由测试里手工构造的 {@link BillRow} 去触发，
     * 而不是让 mock 随机造假，否则测出来的问题分不清是逻辑错还是数据假。
     */
    @Override
    public List<BillRow> downloadBill(LocalDate date) {
        if (billFailure) {
            throw new IllegalStateException("mock 渠道：账单下载失败");
        }
        LocalDateTime from = date.atStartOfDay();
        LocalDateTime to = date.plusDays(1).atStartOfDay();
        return recordMapper.selectList(new LambdaQueryWrapper<PaymentRecord>()
                        .eq(PaymentRecord::getChannel, CHANNEL)
                        .ge(PaymentRecord::getCreatedAt, from)
                        .lt(PaymentRecord::getCreatedAt, to))
                .stream()
                .map(r -> new BillRow(r.getOrderNo(), r.getChannelTradeNo(),
                        r.getAmount(), "SUCCESS", r.getCreatedAt()))
                .toList();
    }

    /** 测试用：让账单下载失败，验证对账任务的失败分支 */
    public void setBillFailure(boolean failure) {
        this.billFailure = failure;
    }

    /**
     * 伪造一条已签名的回调，供收银台和测试使用。
     * <p>
     * 默认流水号按订单号固定生成：用户双击「确认支付」时两次是同一笔，
     * 会撞唯一键走幂等分支，而不是误产生一张退款单。
     */
    public SignedCallback buildCallback(PaymentOrder order) {
        return buildCallback(order, "MOCK-" + order.orderNo());
    }

    public SignedCallback buildCallback(PaymentOrder order, String channelTradeNo) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderNo", order.orderNo());
        payload.put("channelTradeNo", channelTradeNo);
        payload.put("amount", order.payAmount().toPlainString());
        payload.put("paidAt", LocalDateTime.now().toString());

        String body;
        try {
            body = objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("序列化 mock 回调失败", e);
        }
        long timestamp = System.currentTimeMillis();
        return new SignedCallback(body, Map.of(
                HEADER_TIMESTAMP, String.valueOf(timestamp),
                HEADER_SIGNATURE, sign(body, timestamp)));
    }

    /** 计算签名，测试里手改报文时也要用它重新签 */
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

    /** 切故障档位 + 清状态，只给测试和手工演练用 */
    public void resetRefundState(Mode next) {
        this.mode = next;
        this.refunded.clear();
        this.callsById.clear();
        this.refundCalls.set(0);
    }

    /** 渠道一共被调用了几次「发起退款」，用于断言不会重复退 */
    public int refundCalls() {
        return refundCalls.get();
    }

    /** 某一个退款单被发起了几次，测试里用它排除别的数据的干扰 */
    public int refundCalls(Long refundId) {
        AtomicInteger counter = callsById.get(refundId);
        return counter == null ? 0 : counter.get();
    }

    private String channelRefundNo(PaymentRefund refund) {
        return "MOCK-RF-" + refund.getId();
    }

    private String header(Map<String, String> headers, String name) {
        if (headers == null) return null;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    public record SignedCallback(String body, Map<String, String> headers) {
    }
}
