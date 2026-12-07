package com.locallife.review.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.review.mapper.ReviewMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 按商家全部<b>可见</b>评价（status=0）重算平均分并写回 {@code merchant.rating}。
 * <p>
 * 只写「确实有可见评价」的商家：AVG 为 null 时直接返回，绝不把种子评分清成 0。
 * 隐藏评价不参与计算；管理端隐藏/恢复后的重算走 AdminReviewService（那里无可见评价时显式写 0.0）。
 * 商家已不存在时 UPDATE 影响 0 行，评价本身保留，只留一条 warn——订单来自商家，
 * 正常不会走到这里，但不值得为它回滚用户的评价。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReviewMerchantRatingRefresher {

    private final ReviewMapper reviewMapper;
    private final MerchantMapper merchantMapper;

    public void refresh(Long merchantId) {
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

    private static BigDecimal round(BigDecimal value) {
        return value.setScale(1, RoundingMode.HALF_UP);
    }
}
