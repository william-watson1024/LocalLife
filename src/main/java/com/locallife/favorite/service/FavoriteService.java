package com.locallife.favorite.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.favorite.entity.UserFavorite;
import com.locallife.favorite.mapper.UserFavoriteMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用户收藏商家 / 套餐。
 * <p>
 * 所有方法的第一参数都是 {@code userId}，并且只允许 controller 从
 * {@code UserContext.userId()} 取：收藏是「我的」数据，不能接受前端传 user_id。
 * <p>
 * 列表采用「先分页收藏、再批量回填」：一页里可能同时有商家和套餐，
 * 商家一次 {@code selectBatchIds}，套餐一次、套餐所属商家再一次，最多三条查询，
 * 不按行循环查库。目标被删除时对应字段留 null，行本身仍返回，
 * 前端据此显示「已下架/不存在」，用户才有机会取消这条收藏。
 */
@Service
@RequiredArgsConstructor
public class FavoriteService {

    /** {@code /status} 一次最多查询的目标数，和列表一页上限 100 对齐 */
    private static final int MAX_STATUS_TARGETS = 100;

    private final UserFavoriteMapper favoriteMapper;
    private final MerchantMapper merchantMapper;
    private final ProductMapper productMapper;

    /**
     * 收藏列表行：商家行与套餐行字段不同，用 sealed 接口区分，
     * 避免两种行都塞进一个「大而全」的对象、把无关字段序列化给前端。
     */
    public sealed interface FavoriteRow permits MerchantFavoriteRow, ProductFavoriteRow {}

    /** 商家收藏行。商家被删时除 id 外的业务字段全为 null。 */
    public record MerchantFavoriteRow(
            Long favoriteId,
            String targetType,
            Long targetId,
            String merchantName,
            String category,
            BigDecimal rating,
            String address,
            Integer openStatus) implements FavoriteRow {}

    /** 套餐收藏行。套餐被删时商品字段为 null；商家被删时 merchantName 为 null。 */
    public record ProductFavoriteRow(
            Long favoriteId,
            String targetType,
            Long targetId,
            String productTitle,
            BigDecimal price,
            Long merchantId,
            String merchantName,
            Integer productStatus) implements FavoriteRow {}

    /**
     * 收藏。targetType 非法 400；商家/套餐不存在 404；重复收藏幂等成功。
     * <p>
     * 存在性校验只按主键，不套用 C 端「营业中/上架」过滤：用户收藏后商家停业、
     * 套餐下架时，这条收藏仍然应该保留，否则列表会出现「收藏自己消失」的错觉。
     */
    public void add(Long userId, String targetType, Long targetId) {
        String type = requireTargetType(targetType);
        requireTargetId(targetId);
        ensureTargetExists(type, targetId);

        UserFavorite favorite = new UserFavorite();
        favorite.setUserId(userId);
        favorite.setTargetType(type);
        favorite.setTargetId(targetId);
        favoriteMapper.insertIgnore(favorite);
    }

    /** 取消收藏：只删当前用户自己的那一行，没收藏过也返回成功（幂等）。 */
    public void remove(Long userId, String targetType, Long targetId) {
        String type = requireTargetType(targetType);
        requireTargetId(targetId);
        favoriteMapper.delete(new LambdaQueryWrapper<UserFavorite>()
                .eq(UserFavorite::getUserId, userId)
                .eq(UserFavorite::getTargetType, type)
                .eq(UserFavorite::getTargetId, targetId));
    }

    /**
     * 我的收藏。targetType 不传看全部，按收藏时间倒序。
     * <p>
     * id 是 tie-breaker：同一秒收藏两条时不能靠数据库默认顺序，否则翻页会重复/漏。
     */
    public PageResult<FavoriteRow> list(Long userId, String targetType, PageQuery query) {
        String type = StringUtils.hasText(targetType) ? requireTargetType(targetType) : null;

        LambdaQueryWrapper<UserFavorite> wrapper = new LambdaQueryWrapper<UserFavorite>()
                .eq(UserFavorite::getUserId, userId)
                .eq(type != null, UserFavorite::getTargetType, type)
                .orderByDesc(UserFavorite::getCreatedAt)
                .orderByDesc(UserFavorite::getId);
        IPage<UserFavorite> page = favoriteMapper.selectPage(query.toPage(), wrapper);

        Set<Long> merchantIds = new HashSet<>();
        Set<Long> productIds = new HashSet<>();
        for (UserFavorite favorite : page.getRecords()) {
            if (UserFavorite.TARGET_MERCHANT.equals(favorite.getTargetType())) {
                merchantIds.add(favorite.getTargetId());
            } else if (UserFavorite.TARGET_PRODUCT.equals(favorite.getTargetType())) {
                productIds.add(favorite.getTargetId());
            }
        }

        Map<Long, Product> products = loadProducts(productIds);
        Map<Long, Merchant> merchants = loadMerchants(merchantIds);
        // 套餐行也要展示商家名：把套餐所属商家和商家收藏的 id 合并成一次批量查询
        Set<Long> productMerchantIds = new HashSet<>();
        for (Product product : products.values()) {
            if (product.getMerchantId() != null) productMerchantIds.add(product.getMerchantId());
        }
        productMerchantIds.removeAll(merchants.keySet());
        merchants.putAll(loadMerchants(productMerchantIds));

        List<FavoriteRow> rows = new ArrayList<>(page.getRecords().size());
        for (UserFavorite favorite : page.getRecords()) {
            if (UserFavorite.TARGET_MERCHANT.equals(favorite.getTargetType())) {
                Merchant merchant = merchants.get(favorite.getTargetId());
                rows.add(new MerchantFavoriteRow(
                        favorite.getId(),
                        favorite.getTargetType(),
                        favorite.getTargetId(),
                        merchant == null ? null : merchant.getName(),
                        merchant == null ? null : merchant.getCategory(),
                        merchant == null ? null : merchant.getRating(),
                        merchant == null ? null : merchant.getAddress(),
                        merchant == null ? null : merchant.getOpenStatus()));
            } else if (UserFavorite.TARGET_PRODUCT.equals(favorite.getTargetType())) {
                Product product = products.get(favorite.getTargetId());
                Merchant merchant = product == null ? null : merchants.get(product.getMerchantId());
                rows.add(new ProductFavoriteRow(
                        favorite.getId(),
                        favorite.getTargetType(),
                        favorite.getTargetId(),
                        product == null ? null : product.getTitle(),
                        product == null ? null : product.getSalePrice(),
                        product == null ? null : product.getMerchantId(),
                        merchant == null ? null : merchant.getName(),
                        product == null ? null : product.getStatus()));
            }
        }

        Page<FavoriteRow> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(rows);
        return PageResult.of(out);
    }

    /**
     * 批量收藏状态，供列表心形回显。
     * <p>
     * 返回里包含请求的<b>每一个</b> id：已收藏 true，未收藏 false。
     * 只返回 true 的话，前端分不清「没收藏」和「这一页还没查」，心形会闪。
     */
    public Map<String, Boolean> status(Long userId, String targetType, String targetIds) {
        String type = requireTargetType(targetType);
        List<Long> ids = parseTargetIds(targetIds);

        List<UserFavorite> rows = favoriteMapper.selectList(new LambdaQueryWrapper<UserFavorite>()
                .eq(UserFavorite::getUserId, userId)
                .eq(UserFavorite::getTargetType, type)
                .in(UserFavorite::getTargetId, ids));
        Set<Long> favorited = new HashSet<>();
        for (UserFavorite row : rows) favorited.add(row.getTargetId());

        Map<String, Boolean> result = new LinkedHashMap<>();
        for (Long id : ids) result.put(String.valueOf(id), favorited.contains(id));
        return result;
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

    private Map<Long, Merchant> loadMerchants(Set<Long> ids) {
        Map<Long, Merchant> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        for (Merchant merchant : merchantMapper.selectBatchIds(ids)) {
            out.put(merchant.getId(), merchant);
        }
        return out;
    }

    private Map<Long, Product> loadProducts(Set<Long> ids) {
        Map<Long, Product> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        for (Product product : productMapper.selectBatchIds(ids)) {
            out.put(product.getId(), product);
        }
        return out;
    }

    private static String requireTargetType(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetType 不能为空");
        }
        String type = raw.trim();
        if (!UserFavorite.TARGET_MERCHANT.equals(type) && !UserFavorite.TARGET_PRODUCT.equals(type)) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetType 只支持 MERCHANT / PRODUCT");
        }
        return type;
    }

    private static void requireTargetId(Long targetId) {
        if (targetId == null || targetId <= 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetId 不合法");
        }
    }

    /**
     * {@code targetIds} 是逗号分隔的 id 串。去重后按请求顺序返回；
     * 超过上限按<b>原始项数</b>算，重复写 101 个 1 同样拒绝。
     */
    private static List<Long> parseTargetIds(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetIds 不能为空");
        }
        String[] parts = raw.split(",", -1);
        if (parts.length > MAX_STATUS_TARGETS) {
            throw new BizException(ResultCode.PARAM_ERROR,
                    "targetIds 最多 " + MAX_STATUS_TARGETS + " 个");
        }
        LinkedHashSet<Long> ids = new LinkedHashSet<>();
        for (String part : parts) {
            String text = part.trim();
            long id;
            try {
                id = Long.parseLong(text);
            } catch (NumberFormatException e) {
                throw new BizException(ResultCode.PARAM_ERROR, "targetIds 不合法");
            }
            if (id <= 0) {
                throw new BizException(ResultCode.PARAM_ERROR, "targetIds 不合法");
            }
            ids.add(id);
        }
        if (ids.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "targetIds 不能为空");
        }
        return new ArrayList<>(ids);
    }
}
