package com.locallife.coupon.task;

import org.slf4j.Logger;

import java.util.function.LongConsumer;

/**
 * 执行类 MQ 消息的统一入口：payload 就是 taskId。
 * <p>
 * V1 整份执行与 V2 读取消费者对消息的约定完全一致——空白消息直接忽略，
 * 非数字只记一条 warn 后丢弃（消息无法被执行，重投也没用）。
 * 两个消费者只在日志前缀和执行器上不同，所以解析与容错只实现一次。
 */
final class CouponTaskMessages {

    private CouponTaskMessages() {}

    /**
     * 解析 payload 并交给执行器。
     * <p>
     * 捕获范围与旧实现一致：解析和执行都包在 try 内，NumberFormatException
     * （包括执行器内部意外抛出的）只记日志，不触发 MQ 重投。
     */
    static void execute(String payload, Logger log, String logPrefix, LongConsumer executor) {
        if (payload == null || payload.isBlank()) {
            return;
        }
        try {
            executor.accept(Long.parseLong(payload.trim()));
        } catch (NumberFormatException e) {
            log.warn("{}消息格式错误 payload={}", logPrefix, payload);
        }
    }
}
