package com.locallife.review.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.review.entity.Review;
import org.springframework.util.StringUtils;

/**
 * 评价参数的业务口径：订单号、评分、内容长度的校验。
 * <p>
 * controller 的注解负责快速拒绝并给出字段级文案，这里的校验是直接调用 service 时的最后一道，
 * 两处文案保持一致。
 */
final class ReviewValidation {

    private ReviewValidation() {
    }

    static String requireOrderNo(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少订单号");
        }
        String no = raw.trim();
        if (no.length() > 32) {
            throw new BizException(ResultCode.PARAM_ERROR, "订单号不正确");
        }
        return no;
    }

    static int requireRating(Integer rating) {
        if (rating == null || rating < Review.MIN_RATING || rating > Review.MAX_RATING) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "评分需在 " + Review.MIN_RATING + "-" + Review.MAX_RATING + " 星之间");
        }
        return rating;
    }

    /** 文字可空：只有空白视为没填，存 null 而不是空串。 */
    static String normalizeContent(String content) {
        if (!StringUtils.hasText(content)) {
            return null;
        }
        String text = content.trim();
        if (text.length() > Review.MAX_CONTENT_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "评价内容最多 " + Review.MAX_CONTENT_LENGTH + " 字");
        }
        return text;
    }
}
