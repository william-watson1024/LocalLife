package com.locallife.aftersale.support;

import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 工单号生成：{@code T} + {@code yyyyMMddHHmmss} + 4 位随机数，共 19 位（{@code ticket_no} 为 32）。
 * <p>
 * 时间前缀方便排查和按天归档；随机后缀降低同一秒内并发提交的撞号概率。
 * 真正兜底的是 {@code uk_ticket_no} 唯一键：Service 捕获 {@code DuplicateKeyException}
 * 后换号重试，不依赖「生成后查库」。
 */
@Component
public class TicketNoGenerator {

    private static final DateTimeFormatter SECOND = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final int RANDOM_BOUND = 10_000;

    public String next() {
        return "T" + LocalDateTime.now().format(SECOND)
                + String.format("%04d", ThreadLocalRandom.current().nextInt(RANDOM_BOUND));
    }
}
