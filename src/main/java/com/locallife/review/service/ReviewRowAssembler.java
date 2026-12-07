package com.locallife.review.service;

import com.locallife.review.entity.Review;
import org.springframework.util.StringUtils;

import java.util.Map;

/**
 * 评价实体到接口行的映射：订单评价行与商家评价行。
 * <p>
 * 纯函数，不查库；昵称缺失（用户被删或没填）时用兜底文案，不能让列表出现空名字。
 */
final class ReviewRowAssembler {

    private static final String ANONYMOUS = "匿名用户";

    private ReviewRowAssembler() {
    }

    static OrderReviewRow toOrderRow(Review review) {
        return new OrderReviewRow(review.getId(), review.getOrderNo(), review.getMerchantId(),
                review.getProductId(), review.getRating(), review.getContent(), review.getCreatedAt());
    }

    static MerchantReviewRow toMerchantRow(Review review, Map<Long, String> nicknames) {
        return new MerchantReviewRow(review.getId(), nicknameOf(nicknames, review.getUserId()),
                review.getRating(), review.getContent(), review.getCreatedAt());
    }

    private static String nicknameOf(Map<Long, String> nicknames, Long userId) {
        String nickname = userId == null ? null : nicknames.get(userId);
        return StringUtils.hasText(nickname) ? nickname : ANONYMOUS;
    }
}
