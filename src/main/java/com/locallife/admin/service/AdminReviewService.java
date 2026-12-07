package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.locallife.admin.support.AdminReviewRowAssembler;
import com.locallife.admin.support.MerchantRatingRefresher;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.support.SearchKeyword;
import com.locallife.review.entity.Review;
import com.locallife.review.mapper.ReviewMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * 平台后台的评价管理：全量查询（含隐藏）+ 隐藏/恢复。
 * <p>
 * <b>不删除数据</b>：隐藏只把 {@code review.status} 改成 1，恢复改成 0；用户侧评价列表、
 * 汇总与商家评分只统计 {@code status = 0}。
 * <p>
 * 查询行由 {@link AdminReviewRowAssembler} 批量回填商家名/商品名/昵称；隐藏/恢复后的评分重算
 * 由 {@link MerchantRatingRefresher} 负责：按该商家<b>可见</b>评价重算 {@code merchant.rating}，
 * 保留 1 位小数 HALF_UP；没有可见评价时显式写 0.0。商家不存在只记 warn，不回滚评价状态。
 * <p>
 * <b>keyword 限制</b>：本期只模糊匹配 {@code review.content}，不匹配用户昵称。
 * 昵称在 {@code user} 表，要支持它得先按昵称查 userId 再 OR 进评价查询（或加子查询）；
 * 任务允许先简化为 content，故这里明确记录，前端占位文案不要写成「搜昵称」。
 */
@Service
@RequiredArgsConstructor
public class AdminReviewService {

    private static final Set<Integer> RATINGS = Set.of(
            Review.MIN_RATING, 2, 3, 4, Review.MAX_RATING);

    private final ReviewMapper reviewMapper;
    private final AdminReviewRowAssembler rowAssembler;
    private final MerchantRatingRefresher ratingRefresher;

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
        String kw = SearchKeyword.normalize(keyword);

        IPage<Review> result = reviewMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<Review>()
                        .eq(merchantId != null, Review::getMerchantId, merchantId)
                        .eq(rating != null, Review::getRating, rating)
                        .eq(status != null, Review::getStatus, status)
                        .like(kw != null, Review::getContent, kw)
                        .orderByDesc(Review::getCreatedAt)
                        .orderByDesc(Review::getId));
        return rowAssembler.assemble(result);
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
        ratingRefresher.refresh(updated.getMerchantId());
        return rowAssembler.assemble(updated);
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
}
