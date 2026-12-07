package com.locallife.favorite.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.favorite.entity.UserFavorite;
import com.locallife.favorite.mapper.UserFavoriteMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.product.entity.Product;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 我的收藏列表。
 * <p>
 * 列表采用「先分页收藏、再批量回填」：一页里可能同时有商家和套餐，
 * 商家一次 {@code selectByIds}，套餐一次、套餐所属商家再一次，最多三条查询，
 * 不按行循环查库。目标被删除时对应字段留 null，行本身仍返回，
 * 前端据此显示「已下架/不存在」，用户才有机会取消这条收藏。
 * <p>
 * 写入在 {@link FavoriteService}，批量心形状态在 {@link FavoriteStatusService}。
 */
@Service
@RequiredArgsConstructor
public class FavoriteQueryService {

    private final UserFavoriteMapper favoriteMapper;
    private final FavoriteTargetLoader targetLoader;

    /**
     * 我的收藏。targetType 不传看全部，按收藏时间倒序。
     * <p>
     * id 是 tie-breaker：同一秒收藏两条时不能靠数据库默认顺序，否则翻页会重复/漏。
     */
    public PageResult<FavoriteRow> list(Long userId, String targetType, PageQuery query) {
        String type = StringUtils.hasText(targetType) ? FavoriteTargets.requireType(targetType) : null;
        IPage<UserFavorite> page = favoriteMapper.selectPage(query.toPage(), listQuery(userId, type));

        Map<Long, Product> products = targetLoader.products(
                targetIdsOf(page.getRecords(), UserFavorite.TARGET_PRODUCT));
        Map<Long, Merchant> merchants = targetLoader.merchantsFor(
                targetIdsOf(page.getRecords(), UserFavorite.TARGET_MERCHANT), products);

        List<FavoriteRow> rows = new ArrayList<>(page.getRecords().size());
        for (UserFavorite favorite : page.getRecords()) {
            FavoriteRow row = FavoriteRowAssembler.toRow(favorite, products, merchants);
            if (row != null) {
                rows.add(row);
            }
        }

        Page<FavoriteRow> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(rows);
        return PageResult.of(out);
    }

    /** 收藏分页查询条件；id 排序与 list 的 tie-breaker 规则对应。 */
    private static LambdaQueryWrapper<UserFavorite> listQuery(Long userId, String type) {
        return new LambdaQueryWrapper<UserFavorite>()
                .eq(UserFavorite::getUserId, userId)
                .eq(type != null, UserFavorite::getTargetType, type)
                .orderByDesc(UserFavorite::getCreatedAt)
                .orderByDesc(UserFavorite::getId);
    }

    /** 本页收藏里指定类型的目标 id，去重后用于批量回填。 */
    private static Set<Long> targetIdsOf(List<UserFavorite> records, String targetType) {
        Set<Long> ids = new HashSet<>();
        for (UserFavorite favorite : records) {
            if (targetType.equals(favorite.getTargetType())) {
                ids.add(favorite.getTargetId());
            }
        }
        return ids;
    }
}
