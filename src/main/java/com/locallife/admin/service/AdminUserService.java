package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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
import com.locallife.order.readmodel.MerchantOrder;
import com.locallife.order.readmodel.MerchantOrderMapper;
import com.locallife.review.entity.Review;
import com.locallife.review.mapper.ReviewMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 平台后台的用户查询与禁用。
 * <p>
 * 账号体系仍只有 {@code user} 表：{@code status} 0 正常 / 1 禁用，{@code is_admin} 0 普通 / 1 管理员。
 * 列表里包含管理员账号，前端用 {@code isAdmin} 标记；<b>管理员不允许经本接口启停</b>。
 * <p>
 * 禁用是条件更新 {@code id + is_admin = 0}，不删数据、不写审计表、不清缓存：
 * C 端 {@code UserGuard} 每个请求都回库查 {@code user.status}，下一次请求立即失效。
 * <p>
 * 统计口径都来自默认库、不扫 {@code orders} 分片：
 * <ul>
 *   <li>{@code merchant_order}：已支付订单数与退款单数（退款按 {@code refund_status} 非空）、最近订单；</li>
 *   <li>{@code review}：评价数（管理员视角含被隐藏的评价）；</li>
 *   <li>{@code user_favorite}：收藏数（商家 + 套餐全部目标）。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class AdminUserService {

    private static final int RECENT_ORDER_LIMIT = 5;
    private static final int KEYWORD_MAX_LENGTH = 64;
    private static final String PHONE_MASK_FALLBACK = "***";

    private final UserMapper userMapper;
    private final MerchantOrderMapper merchantOrderMapper;
    private final ReviewMapper reviewMapper;
    private final UserFavoriteMapper userFavoriteMapper;
    private final MerchantMapper merchantMapper;

    /**
     * 列表行：只给前端展示字段，<b>不包含 passwordHash</b>；手机号已脱敏。
     * {@code isAdmin} 直接用布尔值，前端不必再判断 0/1。
     */
    public record AdminUserRow(
            Long userId,
            String phoneMasked,
            String nickname,
            Integer status,
            boolean isAdmin,
            LocalDateTime createdAt) {}

    /** 用户详情里的最近订单：商家名批量回填，商家被删时为 null。 */
    public record RecentOrderRow(
            String orderNo,
            String merchantName,
            String productTitle,
            BigDecimal payAmount,
            Integer orderStatus,
            LocalDateTime paidAt) {}

    /** 用户详情：手机号完整返回（管理员排障需要），统计数是当前快照。 */
    public record AdminUserDetail(
            Long userId,
            String phone,
            String nickname,
            Integer status,
            boolean isAdmin,
            LocalDateTime createdAt,
            long paidOrderCount,
            long refundOrderCount,
            long reviewCount,
            long favoriteCount,
            List<RecentOrderRow> recentOrders) {}

    /**
     * 用户分页。
     * <p>
     * keyword 模糊匹配 phone / nickname；status、admin 为空表示全部；按 id DESC。
     * status 0 正常 / 1 禁用，admin 0 普通 / 1 管理员，其他值一律 PARAM_ERROR。
     * 查询只 select 列表需要的列，password_hash 连读都不读。
     */
    public PageResult<AdminUserRow> list(String keyword, Integer status, Integer admin,
                                         PageQuery query) {
        requireStatus(status);
        requireAdminFlag(admin);
        String kw = plainKeyword(keyword);

        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<User>()
                .select(User::getId, User::getPhone, User::getNickname,
                        User::getStatus, User::getIsAdmin, User::getCreatedAt)
                .eq(status != null, User::getStatus, status)
                .eq(admin != null, User::getIsAdmin, admin)
                .orderByDesc(User::getId);
        if (kw != null) {
            wrapper.and(w -> w.like(User::getPhone, kw)
                    .or().like(User::getNickname, kw));
        }

        IPage<User> result = userMapper.selectPage(query.toPage(), wrapper);
        Page<AdminUserRow> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream().map(AdminUserService::toRow).toList());
        return PageResult.of(out);
    }

    /**
     * 用户详情；不存在返回 NOT_FOUND「用户不存在」。
     * <p>
     * 订单/退款数来自 {@code merchant_order}，评价数来自 {@code review}（含隐藏），
     * 收藏数来自 {@code user_favorite}。最近 5 单按 paid_at DESC、order_no DESC 取，
     * 和看板「最近订单」口径一致；paid_at 为空的历史补偿行排在最后。
     */
    public AdminUserDetail detail(Long id) {
        User user = requireUser(id);

        long paidOrderCount = count(merchantOrderMapper.selectCount(
                new LambdaQueryWrapper<MerchantOrder>().eq(MerchantOrder::getUserId, id)));
        long refundOrderCount = count(merchantOrderMapper.selectCount(
                new LambdaQueryWrapper<MerchantOrder>()
                        .eq(MerchantOrder::getUserId, id)
                        .isNotNull(MerchantOrder::getRefundStatus)));
        long reviewCount = count(reviewMapper.selectCount(
                new LambdaQueryWrapper<Review>().eq(Review::getUserId, id)));
        long favoriteCount = count(userFavoriteMapper.selectCount(
                new LambdaQueryWrapper<UserFavorite>().eq(UserFavorite::getUserId, id)));

        List<MerchantOrder> recent = merchantOrderMapper.selectList(
                new LambdaQueryWrapper<MerchantOrder>()
                        .eq(MerchantOrder::getUserId, id)
                        .orderByDesc(MerchantOrder::getPaidAt)
                        .orderByDesc(MerchantOrder::getOrderNo)
                        .last("LIMIT " + RECENT_ORDER_LIMIT));
        Map<Long, String> merchantNames = merchantNames(recent);

        return new AdminUserDetail(
                user.getId(),
                user.getPhone(),
                user.getNickname(),
                user.getStatus(),
                isAdmin(user),
                user.getCreatedAt(),
                paidOrderCount,
                refundOrderCount,
                reviewCount,
                favoriteCount,
                recent.stream()
                        .map(row -> new RecentOrderRow(
                                row.getOrderNo(),
                                merchantNames.get(row.getMerchantId()),
                                row.getProductTitle(),
                                row.getPayAmount(),
                                row.getOrderStatus(),
                                row.getPaidAt()))
                        .toList());
    }

    /**
     * 启用/禁用普通用户，返回更新后的列表行。
     * <p>
     * 保护规则：
     * <ul>
     *   <li>目标不存在 → 404「用户不存在」；</li>
     *   <li>目标是管理员 → 403「管理员账号不能在这里禁用」（启用也一样，接口只管普通用户）；</li>
     *   <li>操作自己 → 403「不能禁用自己」兜底（正常被上一条拦住，仍保留）；</li>
     *   <li>UPDATE 带 {@code is_admin = 0}，避免「查完还是普通用户、更新前被提权」的竞态。</li>
     * </ul>
     * 即使目标状态和新状态相同（MySQL 受影响行数为 0）也不算失败，回读当前行返回。
     */
    public AdminUserRow updateStatus(Long operatorId, Long id, int status) {
        requireStatus(status);
        User user = requireUser(id);
        if (isAdmin(user)) {
            throw new BizException(ResultCode.FORBIDDEN, "管理员账号不能在这里禁用");
        }
        if (Objects.equals(operatorId, id)) {
            throw new BizException(ResultCode.FORBIDDEN, "不能禁用自己");
        }

        User patch = new User();
        patch.setStatus(status);
        int affected = userMapper.update(patch, new LambdaUpdateWrapper<User>()
                .eq(User::getId, id)
                .eq(User::getIsAdmin, 0));
        if (affected == 0) {
            // 状态本来就相同（changed rows = 0），或者并发被删/被提权：重新读一次再判断
            User latest = requireUser(id);
            if (isAdmin(latest)) {
                throw new BizException(ResultCode.FORBIDDEN, "管理员账号不能在这里禁用");
            }
            return toRow(latest);
        }
        return toRow(requireUser(id));
    }

    private User requireUser(Long id) {
        User user = id == null ? null : userMapper.selectById(id);
        if (user == null) {
            throw new BizException(ResultCode.NOT_FOUND, "用户不存在");
        }
        return user;
    }

    private Map<Long, String> merchantNames(List<MerchantOrder> rows) {
        Set<Long> ids = rows.stream()
                .map(MerchantOrder::getMerchantId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return merchantMapper.selectByIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getId, Merchant::getName, (a, b) -> a));
    }

    private static AdminUserRow toRow(User user) {
        return new AdminUserRow(
                user.getId(),
                maskPhone(user.getPhone()),
                user.getNickname(),
                user.getStatus(),
                isAdmin(user),
                user.getCreatedAt());
    }

    private static boolean isAdmin(User user) {
        return user.getIsAdmin() != null && user.getIsAdmin() == 1;
    }

    /** 手机号脱敏：138****8000；空值/异常长度返回 ***（与 UserService / AdminOrderService 一致）。 */
    private static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return PHONE_MASK_FALLBACK;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private static long count(Long value) {
        return value == null ? 0L : value;
    }

    private static void requireStatus(Integer status) {
        if (status != null && status != 0 && status != 1) {
            throw new BizException(ResultCode.PARAM_ERROR, "状态不正确");
        }
    }

    private static void requireAdminFlag(Integer admin) {
        if (admin != null && admin != 0 && admin != 1) {
            throw new BizException(ResultCode.PARAM_ERROR, "管理员标记不正确");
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
