package com.locallife.admin.support;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.review.mapper.ReviewMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 商家评分重算：按该商家<b>可见</b>评价的平均分回写 {@code merchant.rating}。
 * <p>
 * 每次隐藏/恢复评价后调用；保留 1 位小数 HALF_UP，没有可见评价时显式写 0.0
 * （管理员显式操作，不能留下隐藏评价的旧分）。商家不存在只记 warn，不回滚评价状态。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MerchantRatingRefresher {

    private final ReviewMapper reviewMapper;
    private final MerchantMapper merchantMapper;

    /** 按可见评价重算并回写商家评分；merchantId 为空表示无需处理。 */
    public void refresh(Long merchantId) {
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
}
