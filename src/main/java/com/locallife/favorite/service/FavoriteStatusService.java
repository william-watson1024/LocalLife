package com.locallife.favorite.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.favorite.entity.UserFavorite;
import com.locallife.favorite.mapper.UserFavoriteMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 批量收藏状态，供列表心形回显。
 * <p>
 * 返回里包含请求的<b>每一个</b> id：已收藏 true，未收藏 false。
 * 只返回 true 的话，前端分不清「没收藏」和「这一页还没查」，心形会闪。
 * <p>
 * 和收藏列表是两个独立的读用例：这里只查收藏关系，不回填商家/套餐信息。
 */
@Service
@RequiredArgsConstructor
public class FavoriteStatusService {

    /** {@code /status} 一次最多查询的目标数，和列表一页上限 100 对齐 */
    private static final int MAX_STATUS_TARGETS = 100;

    private final UserFavoriteMapper favoriteMapper;

    public Map<String, Boolean> status(Long userId, String targetType, String targetIds) {
        String type = FavoriteTargets.requireType(targetType);
        List<Long> ids = parseTargetIds(targetIds);

        List<UserFavorite> rows = favoriteMapper.selectList(new LambdaQueryWrapper<UserFavorite>()
                .eq(UserFavorite::getUserId, userId)
                .eq(UserFavorite::getTargetType, type)
                .in(UserFavorite::getTargetId, ids));
        Set<Long> favorited = new HashSet<>();
        for (UserFavorite row : rows) {
            favorited.add(row.getTargetId());
        }

        Map<String, Boolean> result = new LinkedHashMap<>();
        for (Long id : ids) {
            result.put(String.valueOf(id), favorited.contains(id));
        }
        return result;
    }

    /**
     * {@code targetIds} 是逗号分隔的 id 串。去重后按请求顺序返回；
     * 超过上限按<b>原始项数</b>算，重复写 101 个 1 同样拒绝。
     */
    private static List<Long> parseTargetIds(String raw) {
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (String part : splitTargetIds(raw)) {
            ids.add(parseTargetId(part));
        }
        if (ids.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetIds 不能为空");
        }
        return new ArrayList<>(ids);
    }

    /** 按逗号切开并校验原始项数：空串与超上限都在这里拒绝。 */
    private static String[] splitTargetIds(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetIds 不能为空");
        }
        String[] parts = raw.split(",", -1);
        if (parts.length > MAX_STATUS_TARGETS) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "targetIds 最多 " + MAX_STATUS_TARGETS + " 个");
        }
        return parts;
    }

    /** 单项必须是正整数；逗号串里的空项、非数字同样按不合法拒绝。 */
    private static long parseTargetId(String part) {
        long id;
        try {
            id = Long.parseLong(part.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetIds 不合法");
        }
        if (id <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetIds 不合法");
        }
        return id;
    }
}
