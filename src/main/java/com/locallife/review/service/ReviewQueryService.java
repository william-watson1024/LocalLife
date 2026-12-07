package com.locallife.review.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.review.entity.Review;
import com.locallife.review.mapper.ReviewMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/**
 * 商家维度的评价查询：评价列表与评分汇总。
 * <p>
 * 只统计 {@code status=0} 的可见评价；昵称回填在 {@link ReviewNicknameLoader}，
 * 商家存在性校验在 {@link ReviewMerchantGuard}。
 */
@Service
@RequiredArgsConstructor
public class ReviewQueryService {

    private final ReviewMapper reviewMapper;
    private final ReviewMerchantGuard merchantGuard;
    private final ReviewNicknameLoader nicknameLoader;

    /**
     * 商家评价列表（只含 status=0 的可见评价），按时间倒序。{@code id} 是 tie-breaker：
     * 同一秒的两条评价不能靠数据库默认顺序，否则翻页会重复/漏。
     */
    public PageResult<MerchantReviewRow> merchantReviews(Long merchantId, PageQuery query) {
        merchantGuard.requireExists(merchantId);

        Page<Review> page = reviewMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<Review>()
                        .eq(Review::getMerchantId, merchantId)
                        .eq(Review::getStatus, Review.STATUS_VISIBLE)
                        .orderByDesc(Review::getCreatedAt)
                        .orderByDesc(Review::getId));
        Map<Long, String> nicknames = nicknameLoader.nicknames(page.getRecords());

        Page<MerchantReviewRow> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(page.getRecords().stream()
                .map(r -> ReviewRowAssembler.toMerchantRow(r, nicknames))
                .toList());
        return PageResult.of(out);
    }

    /** 商家评分汇总：平均分保留 1 位（HALF_UP），没有可见评价时是 0.0 而不是 null。 */
    public RatingSummary summary(Long merchantId) {
        merchantGuard.requireExists(merchantId);
        long count = reviewMapper.selectMerchantCount(merchantId);
        if (count == 0) {
            return new RatingSummary(zeroRating(), 0);
        }
        BigDecimal average = reviewMapper.selectAverageRating(merchantId);
        return new RatingSummary(average == null ? zeroRating() : round(average), count);
    }

    private static BigDecimal round(BigDecimal value) {
        return value.setScale(1, RoundingMode.HALF_UP);
    }

    private static BigDecimal zeroRating() {
        return BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);
    }
}
