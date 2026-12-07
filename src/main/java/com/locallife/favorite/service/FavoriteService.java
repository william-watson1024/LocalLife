package com.locallife.favorite.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.favorite.entity.UserFavorite;
import com.locallife.favorite.mapper.UserFavoriteMapper;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 用户收藏商家 / 套餐的写入口。
 * <p>
 * 所有方法的第一参数都是 {@code userId}，并且只允许 controller 从
 * {@code UserContext.userId()} 取：收藏是「我的」数据，不能接受前端传 user_id。
 * <p>
 * 列表在 {@link FavoriteQueryService}，批量状态在 {@link FavoriteStatusService}；
 * 目标参数口径统一由 {@link FavoriteTargets} 维护。
 */
@Service
@RequiredArgsConstructor
public class FavoriteService {

    private final UserFavoriteMapper favoriteMapper;
    private final MerchantMapper merchantMapper;
    private final ProductMapper productMapper;

    /**
     * 收藏。targetType 非法 400；商家/套餐不存在 404；重复收藏幂等成功。
     * <p>
     * 存在性校验只按主键，不套用 C 端「营业中/上架」过滤：用户收藏后商家停业、
     * 套餐下架时，这条收藏仍然应该保留，否则列表会出现「收藏自己消失」的错觉。
     */
    public void add(Long userId, String targetType, Long targetId) {
        String type = FavoriteTargets.requireType(targetType);
        FavoriteTargets.requireId(targetId);
        ensureTargetExists(type, targetId);

        UserFavorite favorite = new UserFavorite();
        favorite.setUserId(userId);
        favorite.setTargetType(type);
        favorite.setTargetId(targetId);
        favoriteMapper.insertIgnore(favorite);
    }

    /** 取消收藏：只删当前用户自己的那一行，没收藏过也返回成功（幂等）。 */
    public void remove(Long userId, String targetType, Long targetId) {
        String type = FavoriteTargets.requireType(targetType);
        FavoriteTargets.requireId(targetId);
        favoriteMapper.delete(new LambdaQueryWrapper<UserFavorite>()
                .eq(UserFavorite::getUserId, userId)
                .eq(UserFavorite::getTargetType, type)
                .eq(UserFavorite::getTargetId, targetId));
    }

    private void ensureTargetExists(String type, Long targetId) {
        if (UserFavorite.TARGET_MERCHANT.equals(type)) {
            if (merchantMapper.selectById(targetId) == null) {
                throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
            }
            return;
        }
        if (productMapper.selectById(targetId) == null) {
            throw new BizException(ResultCode.NOT_FOUND, "套餐不存在");
        }
    }
}
