package com.locallife.payment.controller;

import com.locallife.payment.service.PaymentCallbackService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * 渠道异步通知入口。**不鉴权**——渠道没有我们的 token，靠报文签名自证身份。
 * <p>
 * 应答规则：
 * <ul>
 *   <li>能处理 / 业务上已经不需要处理 → 200 + SUCCESS，让渠道停止重试；</li>
 *   <li>验签失败、系统异常 → 500 + FAIL，让渠道过一会儿再发。</li>
 * </ul>
 */
@Slf4j
@RestController
@RequestMapping("/api/payments/callback")
@RequiredArgsConstructor
public class PaymentCallbackController {

    private static final Pattern EIGHT_DIGITS = Pattern.compile("(?<!\\d)\\d{8}(?!\\d)");
    private static final String MASK = "********";

    private final PaymentCallbackService callbackService;

    @PostMapping("/{channel}")
    public ResponseEntity<Map<String, String>> callback(@PathVariable String channel,
                                                        @RequestBody String body,
                                                        @RequestHeader Map<String, String> headers) {
        boolean accepted;
        try {
            accepted = callbackService.handle(channel, body, headers);
        } catch (Exception e) {
            // 券码唯一键冲突时，异常消息里会带完整券码（Duplicate entry 'xxxxxxxx' ...）。
            // 这类异常仍然返回 500 让渠道重试，但日志只留脱敏后的异常链。
            if (isUniqueKeyConflict(e)) {
                log.error("[支付回调] 唯一键冲突，让渠道稍后重试 channel={} error={}",
                        channel, sanitize(e));
            } else {
                log.error("[支付回调] 处理异常，让渠道稍后重试 channel={}", channel, e);
            }
            accepted = false;
        }

        if (accepted) {
            return ResponseEntity.ok(Map.of("code", "SUCCESS", "message", "OK"));
        }
        return ResponseEntity.status(500).body(Map.of("code", "FAIL", "message", "retry later"));
    }

    private static boolean isUniqueKeyConflict(Throwable e) {
        Throwable current = e;
        int depth = 0;
        while (current != null && depth++ < 8) {
            if (current instanceof DuplicateKeyException) {
                return true;
            }
            String message = current.getMessage();
            if (message != null && (message.contains("uk_voucher_code") || message.contains("voucher_code"))) {
                return true;
            }
            if (current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String sanitize(Throwable e) {
        StringBuilder message = new StringBuilder();
        Throwable current = e;
        int depth = 0;
        while (current != null && depth++ < 8) {
            if (message.length() > 0) {
                message.append(" <- ");
            }
            message.append(current.getClass().getSimpleName());
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                message.append(": ").append(current.getMessage());
            }
            if (current.getCause() == current) {
                break;
            }
            current = current.getCause();
        }
        return EIGHT_DIGITS.matcher(message.toString()).replaceAll(MASK);
    }
}
