package com.locallife.common.admin;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.springframework.util.StringUtils;

/**
 * 后台管理接口的文本入参规则：去首尾空白、必填/可空语义、长度上限。
 * <p>
 * 活动、公告、平台券、商品等多个管理服务用的是同一套规则，差别只在字段名和错误文案。
 * 「怎么校验」集中在这里，「报什么错」仍由各接口决定，避免把业务文案搬进公共代码。
 */
public final class AdminTexts {

    private AdminTexts() {}

    /** 必填文本：空值和超长给同一句错误文案（活动/公告/券这类「1-N 个字符」的标题）。 */
    public static String required(String value, int maxLength, String message) {
        return required(value, maxLength, message, message);
    }

    /** 必填文本：空值与超长分开报错（商品名这类 DTO 上两种文案不一样的字段）。 */
    public static String required(String value, int maxLength, String blankMessage,
                                  String tooLongMessage) {
        if (!StringUtils.hasText(value)) {
            throw new BizException(ResultCode.PARAM_ERROR, blankMessage);
        }
        return trimToLength(value, maxLength, tooLongMessage);
    }

    /** 可选文本：空白视为未填，返回 null；非空则去空白并校验长度。 */
    public static String optional(String value, int maxLength, String tooLongMessage) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return trimToLength(value, maxLength, tooLongMessage);
    }

    /** 后台列表搜索关键词：空白返回 null（不拼 like 条件），超长直接拒绝。 */
    public static String keyword(String keyword, int maxLength, String tooLongMessage) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        return trimToLength(keyword, maxLength, tooLongMessage);
    }

    private static String trimToLength(String value, int maxLength, String tooLongMessage) {
        String text = value.trim();
        if (text.length() > maxLength) {
            throw new BizException(ResultCode.PARAM_ERROR, tooLongMessage);
        }
        return text;
    }
}
