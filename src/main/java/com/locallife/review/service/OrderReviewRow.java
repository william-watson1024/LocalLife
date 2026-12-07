package com.locallife.review.service;

import java.time.LocalDateTime;

/** 本人订单的评价：带订单/商家/商品 id，订单页据此显示「已评价」并回显内容。 */
public record OrderReviewRow(
        Long id,
        String orderNo,
        Long merchantId,
        Long productId,
        Integer rating,
        String content,
        LocalDateTime createdAt) {
}
