package com.locallife.common.id;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 应用自己签发、同时会进 Redis key 和 MySQL 列的外部 ID（requestId、claimId 等）。
 * <p>
 * 规范只有一条：**统一转成小写 ASCII，再同时用于 Redis 和 MySQL**。
 * MySQL 默认 collation 是 {@code utf8mb4_0900_ai_ci}（大小写不敏感），
 * Redis key 大小写敏感；不先归一化，同一个 ID 在两个存储里会是两个键，
 * 典型后果是「大小写变了就重复预扣、但 MySQL 唯一键只允许一张券」。
 * <p>
 * 只接收 8–64 位 {@code [a-z0-9_-]}。输入里的字母可以大写，构造时统一
 * {@link Locale#ROOT} 转小写；非 ASCII、空格、超长一律拒绝。
 * 外部渠道单号（如 {@code channelTradeNo}）不适用本类：它们的大小写有业务含义，
 * 应保留原样并使用二进制 collation。
 */
public record CanonicalId(String value) {

    private static final Pattern FORMAT = Pattern.compile("^[a-z0-9_-]{8,64}$");

    public CanonicalId {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid canonical id");
        }
    }

    public static CanonicalId of(String raw) {
        if (raw == null) throw new IllegalArgumentException("id is null");
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return new CanonicalId(normalized);
    }

    /** 空值返回 null；用于 requestId 这类可选幂等键。 */
    public static CanonicalId optional(String raw) {
        return raw == null || raw.isBlank() ? null : of(raw);
    }

    public static CanonicalId generate() {
        return new CanonicalId(UUID.randomUUID().toString());
    }

    @Override
    public String toString() {
        return value;
    }
}
