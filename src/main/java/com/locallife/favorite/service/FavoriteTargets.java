package com.locallife.favorite.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.favorite.entity.UserFavorite;
import org.springframework.util.StringUtils;

/**
 * 收藏目标的参数口径：type 只支持商家/套餐，id 必须是正整数。
 * <p>
 * 写接口、列表过滤、批量状态查询共用同一套校验，避免三处各写一份后口径漂移。
 */
public final class FavoriteTargets {

    private FavoriteTargets() {
    }

    /** 规范化并校验 targetType；非法一律 400。 */
    public static String requireType(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetType 不能为空");
        }
        String type = raw.trim();
        if (!UserFavorite.TARGET_MERCHANT.equals(type) && !UserFavorite.TARGET_PRODUCT.equals(type)) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetType 只支持 MERCHANT / PRODUCT");
        }
        return type;
    }

    /** 目标 id 必须是正整数。 */
    public static void requireId(Long targetId) {
        if (targetId == null || targetId <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetId 不合法");
        }
    }
}
