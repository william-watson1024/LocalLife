package com.locallife.notification.support;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 站内通知的文本格式化：截断、空值占位、金额精度。
 * <p>
 * 商户通知和用户通知的措辞不同，但「空值用占位符、金额两位小数、标题/正文长度上限」
 * 是同一套契约；放在一处维护，避免两个通知域各写一份后慢慢漂移。
 */
public final class NotificationText {

    private NotificationText() {}

    /** 截断到指定长度：null 视为空串，前后空白先去掉。 */
    public static String cut(String value, int max) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    /** 空值占位：通知正文里不出现 null。 */
    public static String text(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    /** 金额统一两位小数；null 按 0.00 处理。 */
    public static String money(BigDecimal value) {
        return value == null ? "0.00" : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** 空白值用默认文案兜底，有效值去掉前后空白。 */
    public static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
