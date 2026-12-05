package com.locallife.review.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import com.locallife.review.entity.Review;
import com.locallife.review.mapper.ReviewMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 用户评价：核销后的一单一评，写入后按商家全部可见评价重算平均分。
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
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewService {

    private static final String ANONYMOUS = "匿名用户";

    private final ReviewMapper reviewMapper;
    private final OrderMapper orderMapper;
    private final MerchantMapper merchantMapper;
    private final UserMapper userMapper;

    /** 商家评价列表行：只给前端展示需要的字段，不带 user_id / order_no。 */
    public record MerchantReviewRow(
            Long id,
            String userNickname,
            Integer rating,
            String content,
            LocalDateTime createdAt) {}

    /** 本人订单的评价：带订单/商家/商品 id，订单页据此显示「已评价」并回显内容。 */
    public record OrderReviewRow(
            Long id,
            String orderNo,
            Long merchantId,
            Long productId,
            Integer rating,
            String content,
            LocalDateTime createdAt) {}

    /** 商家评分汇总：average 保留 1 位小数，无可见评价为 0.0；count 为可见评价条数。 */
    public record RatingSummary(BigDecimal average, long count) {}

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
        String no = requireOrderNo(orderNo);
        int score = requireRating(rating);
        String text = normalizeContent(content);

        Order order = orderMapper.selectByOrderNo(userId, no);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        if (order.getStatus() == null || order.getStatus() != Order.VERIFIED) {
            throw new BizException(ResultCode.BIZ_ERROR, "核销后才能评价");
        }
        if (reviewMapper.selectOne(byOrderNo(no)) != null) {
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

        refreshMerchantRating(order.getMerchantId());
        return toOrderRow(review);
    }

    /**
     * 商家评价列表（只含 status=0 的可见评价），按时间倒序。{@code id} 是 tie-breaker：
     * 同一秒的两条评价不能靠数据库默认顺序，否则翻页会重复/漏。
     */
    public PageResult<MerchantReviewRow> merchantReviews(Long merchantId, PageQuery query) {
        requireMerchant(merchantId);

        Page<Review> page = reviewMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<Review>()
                        .eq(Review::getMerchantId, merchantId)
                        .eq(Review::getStatus, Review.STATUS_VISIBLE)
                        .orderByDesc(Review::getCreatedAt)
                        .orderByDesc(Review::getId));
        Map<Long, String> nicknames = nicknames(page.getRecords());

        Page<MerchantReviewRow> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(page.getRecords().stream()
                .map(r -> new MerchantReviewRow(r.getId(), nicknameOf(nicknames, r.getUserId()),
                        r.getRating(), r.getContent(), r.getCreatedAt()))
                .toList());
        return PageResult.of(out);
    }

    /** 商家评分汇总：平均分保留 1 位（HALF_UP），没有可见评价时是 0.0 而不是 null。 */
    public RatingSummary summary(Long merchantId) {
        requireMerchant(merchantId);
        long count = reviewMapper.selectMerchantCount(merchantId);
        if (count == 0) {
            return new RatingSummary(zeroRating(), 0);
        }
        BigDecimal average = reviewMapper.selectAverageRating(merchantId);
        return new RatingSummary(average == null ? zeroRating() : round(average), count);
    }

    /**
     * 本人订单的评价，没有返回 null（前端据此显示「评价 / 已评价」）。
     * 归属校验走订单：不存在/不是本人的单统一 404，和 {@code OrderService.detail} 口径一致。
     */
    public OrderReviewRow orderReview(Long userId, String orderNo) {
        String no = requireOrderNo(orderNo);

        Order order = orderMapper.selectByOrderNo(userId, no);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND, "订单不存在");
        }
        Review review = reviewMapper.selectOne(byOrderNo(no));
        return review == null ? null : toOrderRow(review);
    }

    /**
     * 按该商家全部<b>可见</b>评价（status=0）重算平均分并写回 {@code merchant.rating}。
     * <p>
     * 只写「确实有可见评价」的商家：AVG 为 null 时直接返回，绝不把种子评分清成 0。
     * 隐藏评价不参与计算；管理端隐藏/恢复后的重算走 AdminReviewService（那里无可见评价时显式写 0.0）。
     * 商家已不存在时 UPDATE 影响 0 行，评价本身保留，只留一条 warn——订单来自商家，
     * 正常不会走到这里，但不值得为它回滚用户的评价。
     */
    private void refreshMerchantRating(Long merchantId) {
        if (merchantId == null) {
            return;
        }
        BigDecimal average = reviewMapper.selectAverageRating(merchantId);
        if (average == null) {
            return;
        }
        Merchant patch = new Merchant();
        patch.setRating(round(average));
        int affected = merchantMapper.update(patch,
                new LambdaUpdateWrapper<Merchant>().eq(Merchant::getId, merchantId));
        if (affected == 0) {
            log.warn("[用户评价] 商家不存在，评分未回写 merchantId={}", merchantId);
        }
    }

    /**
     * 商家存在性校验。不复用 {@code MerchantService.detail} 的「营业中」过滤：
     * 评价是历史公开数据，店铺停业后评价仍应可读，否则列表会跟着 404。
     */
    private void requireMerchant(Long merchantId) {
        if (merchantId == null || merchantId <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "商家 id 不正确");
        }
        if (merchantMapper.selectById(merchantId) == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
    }

    /** 一页最多 100 条，一次 {@code selectBatchIds} 回填，不按行查库。 */
    private Map<Long, String> nicknames(List<Review> reviews) {
        if (reviews == null || reviews.isEmpty()) {
            return Map.of();
        }
        List<Long> userIds = reviews.stream()
                .map(Review::getUserId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return userMapper.selectBatchIds(userIds).stream()
                .filter(u -> StringUtils.hasText(u.getNickname()))
                .collect(Collectors.toMap(User::getId, u -> u.getNickname().trim(), (a, b) -> a));
    }

    /** 昵称缺失（用户被删或没填）时用兜底文案，不能让列表出现空名字。 */
    private static String nicknameOf(Map<Long, String> nicknames, Long userId) {
        String nickname = userId == null ? null : nicknames.get(userId);
        return StringUtils.hasText(nickname) ? nickname : ANONYMOUS;
    }

    private static LambdaQueryWrapper<Review> byOrderNo(String orderNo) {
        return new LambdaQueryWrapper<Review>().eq(Review::getOrderNo, orderNo);
    }

    private static OrderReviewRow toOrderRow(Review review) {
        return new OrderReviewRow(review.getId(), review.getOrderNo(), review.getMerchantId(),
                review.getProductId(), review.getRating(), review.getContent(), review.getCreatedAt());
    }

    private static BigDecimal round(BigDecimal value) {
        return value.setScale(1, RoundingMode.HALF_UP);
    }

    private static BigDecimal zeroRating() {
        return BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);
    }

    private static String requireOrderNo(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException(ResultCode.PARAM_ERROR, "缺少订单号");
        }
        String no = raw.trim();
        if (no.length() > 32) {
            throw new BizException(ResultCode.PARAM_ERROR, "订单号不正确");
        }
        return no;
    }

    private static int requireRating(Integer rating) {
        if (rating == null || rating < Review.MIN_RATING || rating > Review.MAX_RATING) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "评分需在 " + Review.MIN_RATING + "-" + Review.MAX_RATING + " 星之间");
        }
        return rating;
    }

    /** 文字可空：只有空白视为没填，存 null 而不是空串。 */
    private static String normalizeContent(String content) {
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
