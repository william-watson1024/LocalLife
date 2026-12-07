package com.locallife.review.service;

import java.time.LocalDateTime;

/** 商家评价列表行：只给前端展示需要的字段，不带 user_id / order_no。 */
public record MerchantReviewRow(
        Long id,
        String userNickname,
        Integer rating,
        String content,
        LocalDateTime createdAt) {
}
