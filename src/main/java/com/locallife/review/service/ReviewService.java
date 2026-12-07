package com.locallife.review.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.review.entity.Review;
import com.locallife.review.mapper.ReviewMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 用户评价的写入口：核销后的一单一评，写入后按商家全部可见评价重算平均分。
 * <p>
 * 评价有 {@code status}（0 显示 / 1 隐藏）：用户侧列表、汇总与商家评分都只统计 0；
 * 隐藏与恢复是管理端行为，见 {@code AdminReviewService}。
 * <p>
 * 所有方法的第一个参数都是 {@code userId}，且只允许 controller 从 {@code UserContext} 取：
 * 评价是「我的」数据，不能接受前端传 user_id。
 * <p>
 * 两条链路分属不同库：订单在分片库（按 {@code user_id} 路由），评价与商家在默认库。
 * 「查订单 → 写评价 → 刷商家评分」不是一个跨库事务，但评价与商家评分同在默认库，
 * 这一段在同一个本地事务里；订单只读，不参与写入。
 * <p>
 * 商家评价列表/汇总在 {@link ReviewQueryService}，本人订单评价在 {@link OrderReviewQueryService}。
 */
@Service
@RequiredArgsConstructor
public class ReviewService {

    private final ReviewMapper reviewMapper;
    private final OrderMapper orderMapper;
    private final ReviewMerchantRatingRefresher ratingRefresher;

    /**
     * 提交评价。
     * <p>
     * 订单按 {@code (user_id, order_no)} 查：不存在与不是本人统一 404，不给人拿单号试探归属的机会。
     * 只有已核销（status=60）的订单能评价；一单一评先查一次，并发时再由 {@code uk_order} 兜底，
     * 撞唯一键同样返回「该订单已评价」，不会产生第二行。
     *
     * @return 落库后的评价行（含 id / createdAt）
     */
    @Transactional
    public OrderReviewRow create(Long userId, String orderNo, Integer rating, String content) {
        String no = ReviewValidation.requireOrderNo(orderNo);
        int score = ReviewValidation.requireRating(rating);
        String text = ReviewValidation.normalizeContent(content);

        Order order = orderMapper.selectByOrderNo(userId, no);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        if (order.getStatus() == null || order.getStatus() != Order.VERIFIED) {
            throw new BizException(ResultCode.BIZ_ERROR, "核销后才能评价");
        }
        if (reviewMapper.selectOne(ReviewQueries.byOrderNo(no)) != null) {
            throw new BizException(ResultCode.BIZ_ERROR, "该订单已评价");
        }

        Review review = new Review();
        review.setUserId(userId);
        review.setOrderNo(no);
        // 快照：订单在分片库，评价落默认库后不再回表
        review.setMerchantId(order.getMerchantId());
        review.setProductId(order.getProductId());
        review.setRating(score);
        review.setContent(text);
        // 显式写 0：不依赖 DDL 默认值，也避免以后默认值调整把新评价写成隐藏
        review.setStatus(Review.STATUS_VISIBLE);
        try {
            reviewMapper.insert(review);
        } catch (DuplicateKeyException e) {
            // 并发提交同一单：唯一键只允许一行，这里翻译成业务错误而不是 500
            throw new BizException(ResultCode.BIZ_ERROR, "该订单已评价");
        }

        ratingRefresher.refresh(order.getMerchantId());
        return ReviewRowAssembler.toOrderRow(review);
    }
}
