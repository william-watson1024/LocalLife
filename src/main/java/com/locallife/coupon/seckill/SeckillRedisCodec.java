package com.locallife.coupon.seckill;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 秒杀 Redis hash 的取值解析。
 * <p>
 * 字段可能缺失、为空串（Lua 写入了空值）或不是数字（历史脏数据），
 * 这里统一归一成 null / 0 / {@link BigDecimal#ZERO}，避免每个读取方各写一套 try/catch。
 */
final class SeckillRedisCodec {

    private SeckillRedisCodec() {}

    static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    static Long parseLong(Object value) {
        if (value == null) return null;
        if (value instanceof Number n) return n.longValue();
        String text = String.valueOf(value).trim();
        if (text.isEmpty()) return null;
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Integer parseInt(Object value) {
        Long v = parseLong(value);
        return v == null ? null : v.intValue();
    }

    static BigDecimal decimal(Object value) {
        if (value == null) return BigDecimal.ZERO;
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    static long asLong(Object value) {
        Long v = parseLong(value);
        return v == null ? 0 : v;
    }

    static long value(Map<Object, Object> map, String field) {
        Long v = parseLong(map.get(field));
        return v == null ? 0 : v;
    }
}
