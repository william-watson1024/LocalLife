package com.locallife.review.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.review.entity.Review;
import com.locallife.review.mapper.ReviewMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 本人订单评价的读取。
 * <p>
 * 归属校验走订单：不存在/不是本人的单统一 404，和 {@code OrderService.detail} 口径一致。
 * 与商家维度的评价列表分开，避免商家查询把订单库的分片依赖带进来。
 */
@Service
@RequiredArgsConstructor
public class OrderReviewQueryService {

    private final OrderMapper orderMapper;
    private final ReviewMapper reviewMapper;

    /**
     * 本人订单的评价，没有返回 null（前端据此显示「评价 / 已评价」）。
     */
    public OrderReviewRow orderReview(Long userId, String orderNo) {
        String no = ReviewValidation.requireOrderNo(orderNo);

        Order order = orderMapper.selectByOrderNo(userId, no);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        Review review = reviewMapper.selectOne(ReviewQueries.byOrderNo(no));
        return review == null ? null : ReviewRowAssembler.toOrderRow(review);
    }
}
