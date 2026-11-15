package com.locallife.payment.controller;

import com.locallife.payment.service.PaymentCallbackService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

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

    private final PaymentCallbackService callbackService;

    @PostMapping("/{channel}")
    public ResponseEntity<Map<String, String>> callback(@PathVariable String channel,
                                                        @RequestBody String body,
                                                        @RequestHeader Map<String, String> headers) {
        boolean accepted;
        try {
            accepted = callbackService.handle(channel, body, headers);
        } catch (Exception e) {
            log.error("[支付回调] 处理异常，让渠道稍后重试 channel={}", channel, e);
            accepted = false;
        }

        if (accepted) {
            return ResponseEntity.ok(Map.of("code", "SUCCESS", "message", "OK"));
        }
        return ResponseEntity.status(500).body(Map.of("code", "FAIL", "message", "retry later"));
    }
}
