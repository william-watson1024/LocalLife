package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import com.locallife.review.entity.Review;
import com.locallife.review.mapper.ReviewMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 平台后台的评价管理：全量查询（含隐藏）+ 隐藏/恢复。
 * <p>
 * <b>不删除数据</b>：隐藏只把 {@code review.status} 改成 1，恢复改成 0；用户侧评价列表、
 * 汇总与商家评分只统计 {@code status = 0}。
 * <p>
 * <b>评分重算口径</b>：每次隐藏/恢复后按该商家<b>可见</b>评价重算 {@code merchant.rating}，
 * 保留 1 位小数 HALF_UP；没有可见评价时显式写 0.0（管理员显式操作，不能留下隐藏评价的旧分）。
 * 商家不存在只记 warn，不回滚评价状态。
 * <p>
 * <b>keyword 限制</b>：本期只模糊匹配 {@code review.content}，不匹配用户昵称。
 * 昵称在 {@code user} 表，要支持它得先按昵称查 userId 再 OR 进评价查询（或加子查询）；
 * 任务允许先简化为 content，故这里明确记录，前端占位文案不要写成「搜昵称」。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminReviewService {

    private static final int KEYWORD_MAX_LENGTH = 64;
    private static final Set<Integer> RATINGS = Set.of(
            Review.MIN_RATING, 2, 3, 4, Review.MAX_RATING);

    private final ReviewMapper reviewMapper;
    private final MerchantMapper merchantMapper;
    private final ProductMapper productMapper;
    private final UserMapper userMapper;

    /** 评价行：含隐藏状态；商家名/商品名/用户昵称批量回填，目标被删时为 null。 */
    public record AdminReviewRow(
            Long id,
            Long userId,
            String userNickname,
            Long merchantId,
            String merchantName,
            Long productId,
            String productTitle,
            Integer rating,
            String content,
            Integer status,
            LocalDateTime createdAt) {}

    /**
     * 全量评价分页（含 status=1 的隐藏评价）。
     * <p>
     * 筛选：merchantId / rating（1-5）/ status（0 显示 1 隐藏，为空看全部）/ keyword（只匹配 content）。
     * 排序：created_at DESC、id DESC，同一秒用 id 兜底，翻页不重不漏。
     */
    public PageResult<AdminReviewRow> list(Long merchantId, Integer rating, Integer status,
                                           String keyword, PageQuery query) {
        requireRating(rating);
        requireStatus(status);
        String kw = plainKeyword(keyword);

        IPage<Review> result = reviewMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<Review>()
                        .eq(merchantId != null, Review::getMerchantId, merchantId)
                        .eq(rating != null, Review::getRating, rating)
                        .eq(status != null, Review::getStatus, status)
                        .like(kw != null, Review::getContent, kw)
                        .orderByDesc(Review::getCreatedAt)
                        .orderByDesc(Review::getId));

        List<Review> reviews = result.getRecords();
        Map<Long, String> merchantNames = merchantNames(reviews);
        Map<Long, String> productTitles = productTitles(reviews);
        Map<Long, String> nicknames = nicknames(reviews);

        Page<AdminReviewRow> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(reviews.stream()
                .map(row -> toRow(row, merchantNames, productTitles, nicknames))
                .toList());
        return PageResult.of(out);
    }

    /**
     * 隐藏（1）/ 恢复（0）评价，返回更新后的评价行。
     * <p>
     * 条件更新 ({@code WHERE id = ?})，不删数据；评价不存在 404「评价不存在」。
     * 评价与商家同在默认库，状态与 {@code merchant.rating} 放在同一个本地事务里。
     */
    @Transactional
    public AdminReviewRow updateStatus(Long id, int status) {
        requireStatus(status);
        Review existing = id == null ? null : reviewMapper.selectById(id);
        if (existing == null) {
            throw new BizException(ResultCode.NOT_FOUND, "评价不存在");
        }

        Review patch = new Review();
        patch.setStatus(status);
        reviewMapper.update(patch, new LambdaUpdateWrapper<Review>().eq(Review::getId, id));

        Review updated = reviewMapper.selectById(id);
        if (updated == null) {
            throw new BizException(ResultCode.NOT_FOUND, "评价不存在");
        }
        refreshMerchantRating(updated.getMerchantId());
        return toRow(updated, merchantNames(List.of(updated)),
                productTitles(List.of(updated)), nicknames(List.of(updated)));
    }

    /**
     * 按可见评价重算商家评分：AVG 为 null 时写 0.0（不是跳过），并保留 1 位小数 HALF_UP。
     * 商家不存在（或已被删）只 warn：评价状态已生效，不该为历史商家回滚。
     */
    private void refreshMerchantRating(Long merchantId) {
        if (merchantId == null) {
            return;
        }
        Merchant merchant = merchantMapper.selectById(merchantId);
        if (merchant == null) {
            log.warn("[管理端评价] 商家不存在，评分未回写 merchantId={}", merchantId);
            return;
        }
        BigDecimal average = reviewMapper.selectAverageRating(merchantId);
        BigDecimal rating = average == null
                ? BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP)
                : average.setScale(1, RoundingMode.HALF_UP);
        if (merchant.getRating() != null && rating.compareTo(merchant.getRating()) == 0) {
            // 分数没变：MySQL 的 affected rows 会是 0，提前返回避免误判「商家不存在」
            return;
        }
        Merchant patch = new Merchant();
        patch.setRating(rating);
        merchantMapper.update(patch, new LambdaUpdateWrapper<Merchant>().eq(Merchant::getId, merchantId));
    }

    private static AdminReviewRow toRow(Review review, Map<Long, String> merchantNames,
                                        Map<Long, String> productTitles,
                                        Map<Long, String> nicknames) {
        return new AdminReviewRow(
                review.getId(),
                review.getUserId(),
                nicknames.get(review.getUserId()),
                review.getMerchantId(),
                merchantNames.get(review.getMerchantId()),
                review.getProductId(),
                productTitles.get(review.getProductId()),
                review.getRating(),
                review.getContent(),
                review.getStatus(),
                review.getCreatedAt());
    }

    private Map<Long, String> merchantNames(List<Review> rows) {
        Set<Long> ids = rows.stream()
                .map(Review::getMerchantId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return merchantMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getId, Merchant::getName, (a, b) -> a));
    }

    private Map<Long, String> productTitles(List<Review> rows) {
        Set<Long> ids = rows.stream()
                .map(Review::getProductId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return productMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(Product::getId, Product::getTitle, (a, b) -> a));
    }

    /** 昵称缺失（用户被删或没填）时为 null，管理员看到的是真实数据，不套「匿名用户」。 */
    private Map<Long, String> nicknames(List<Review> rows) {
        Set<Long> ids = rows.stream()
                .map(Review::getUserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return userMapper.selectByIds(ids).stream()
                .filter(u -> StringUtils.hasText(u.getNickname()))
                .collect(Collectors.toMap(User::getId, u -> u.getNickname().trim(), (a, b) -> a));
    }

    private static void requireRating(Integer rating) {
        if (rating != null && !RATINGS.contains(rating)) {
            throw new BizException(ResultCode.PARAM_ERROR, "评分不正确");
        }
    }

    private static void requireStatus(Integer status) {
        if (status != null && status != Review.STATUS_VISIBLE && status != Review.STATUS_HIDDEN) {
            throw new BizException(ResultCode.PARAM_ERROR, "评价状态不正确");
        }
    }

    private static String plainKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.length() > KEYWORD_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "搜索关键词过长");
        }
        return kw;
    }
}
