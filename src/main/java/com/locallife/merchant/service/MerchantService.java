package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.admin.mapper.AdminMerchantMapper;
import com.locallife.admin.model.AdminMerchantStats;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MerchantService {

    /** 佣金率落库/展示的小数位：和 merchant_settlement.commission_rate 的 DECIMAL(5,4) 一致。 */
    private static final int RATE_SCALE = 4;

    private final MerchantMapper merchantMapper;
    private final ProductMapper productMapper;
    private final AdminMerchantMapper adminMerchantMapper;

    /**
     * 全局佣金率：单店没有覆盖时用它。与 {@code MerchantSettlementService} 读同一个配置项，
     * 保证「详情页看到的费率」和「结算实际使用的费率」是同一个数。
     */
    @Value("${settlement.commission-rate:0.10}")
    private BigDecimal commissionRate;

    /**
     * 商家列表。keyword 同时匹配店名 / 品类 / 地址 / 标签——
     * 页面上的占位符写的是「搜店名、品类、街区」，服务端只搜店名就是骗人。
     * <p>
     * 价格、评分、包间、地铁距离同样写进 WHERE，先过滤再 {@code selectPage}；
     * 不能先取前 N 条再由调用方过滤，否则「符合条件的商家」会被分页截断。
     */
    public PageResult<Merchant> list(MerchantListQuery query, PageQuery page) {
        String kw = StringUtils.hasText(query.keyword()) ? query.keyword().trim() : null;
        LambdaQueryWrapper<Merchant> w = new LambdaQueryWrapper<Merchant>()
                // 平台账号正常只代表能登录；C 端只展示真正开门营业的店
                .eq(Merchant::getStatus, 1)
                .eq(Merchant::getOpenStatus, 1)
                .eq(StringUtils.hasText(query.category()), Merchant::getCategory, query.category())
                .le(query.maxAvgPrice() != null, Merchant::getAvgPrice, query.maxAvgPrice())
                .ge(query.minRating() != null, Merchant::getRating, query.minRating())
                .eq(query.hasPrivateRoom() != null, Merchant::getHasPrivateRoom,
                        Boolean.TRUE.equals(query.hasPrivateRoom()) ? 1 : 0)
                .le(query.maxMetroDistanceM() != null, Merchant::getMetroDistanceM,
                        query.maxMetroDistanceM());
        if (kw != null) {
            w.and(x -> x.like(Merchant::getName, kw)
                    .or().like(Merchant::getCategory, kw)
                    .or().like(Merchant::getAddress, kw)
                    .or().like(Merchant::getTags, kw));
        }
        // id 是 tie-breaker：同评分的商家不能靠数据库默认顺序，否则翻页会重复/漏
        w.orderByDesc(Merchant::getRating).orderByDesc(Merchant::getId);
        return PageResult.of(merchantMapper.selectPage(page.toPage(), w));
    }

    /** 分类下拉：从全库取。分页后当前页可能只含一两个品类，不能在页面上算 */
    public List<String> categories() {
        return merchantMapper.selectCategories();
    }

    public Merchant detail(Long id) {
        Merchant m = merchantMapper.selectById(id);
        // 停用、待开业、停业对 C 端都是「不存在」，不暴露商家的账号状态
        if (m == null || m.getStatus() == null || m.getStatus() != 1
                || m.getOpenStatus() == null || m.getOpenStatus() != 1) {
            throw new BizException(ResultCode.NOT_FOUND, "merchant not found");
        }
        return m;
    }

    public PageResult<Product> products(Long merchantId, PageQuery query) {
        // 商家详情不可见时，店内套餐也不该能被单独翻出来；统一走 detail 的 NOT_FOUND
        detail(merchantId);
        return PageResult.of(productMapper.selectPage(query.toPage(),
                new LambdaQueryWrapper<Product>()
                        .eq(Product::getMerchantId, merchantId)
                        .eq(Product::getStatus, 1)
                        .orderByAsc(Product::getSalePrice)
                        .orderByAsc(Product::getId)));
    }

    /**
     * 平台后台商家列表：与 C 端不同，这里包含已停用商家，也不强制 status = 1。
     * keyword 只匹配店名 / 地址；status / openStatus 为空表示全部。按 id DESC，分页前先过滤。
     */
    public PageResult<Merchant> adminList(String keyword, Integer status, Integer openStatus,
                                          PageQuery query) {
        validateAdminFilters(status, openStatus);
        String kw = StringUtils.hasText(keyword) ? keyword.trim() : null;
        LambdaQueryWrapper<Merchant> w = new LambdaQueryWrapper<Merchant>()
                .eq(status != null, Merchant::getStatus, status)
                .eq(openStatus != null, Merchant::getOpenStatus, openStatus)
                .orderByDesc(Merchant::getId);
        if (kw != null) {
            w.and(x -> x.like(Merchant::getName, kw)
                    .or().like(Merchant::getAddress, kw));
        }
        return PageResult.of(merchantMapper.selectPage(query.toPage(), w));
    }

    /** 平台后台列表的筛选值校验：status 只认 0/1，openStatus 只认 0-2，null 表示全部。 */
    private static void validateAdminFilters(Integer status, Integer openStatus) {
        if (status != null && status != 0 && status != 1) {
            throw new BizException(ResultCode.PARAM_ERROR, "状态不正确");
        }
        if (openStatus != null && (openStatus < 0 || openStatus > 2)) {
            throw new BizException(ResultCode.PARAM_ERROR, "营业状态不正确");
        }
    }

    /**
     * 平台后台启停商家：只按 id 做条件更新，id 不存在时受影响行数为 0。
     * <p>
     * 停用不删数据、不清缓存：C 端列表/详情与分类接口都按 status=1 过滤，
     * 商户登录和 {@code MerchantGuard} 每次请求都回库校验 {@code merchant.status}，
     * 因此下一次请求就会生效。
     */
    public Merchant adminUpdateStatus(Long id, int status) {
        Merchant patch = new Merchant();
        patch.setStatus(status);
        int affected = merchantMapper.update(patch,
                new LambdaUpdateWrapper<Merchant>().eq(Merchant::getId, id));
        if (affected == 0) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        Merchant updated = merchantMapper.selectById(id);
        if (updated == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        return updated;
    }

    /**
     * 平台后台商家详情：基础信息 + 单店佣金率/生效佣金率 + 店内资源与经营统计。
     * <p>
     * 与 C 端 {@link #detail(Long)} 不同：这里不按 {@code status/openStatus} 过滤，
     * 停用/待开业/停业的商家也要能看，只有 id 不存在才 404「商家不存在」。
     * 统计全部来自默认库单表（商品、员工、券模板、订单读模型、核销读模型、结算账单），
     * 不扫 {@code orders} 分片。
     */
    public AdminMerchantDetail adminDetail(Long id) {
        Merchant merchant = id == null ? null : merchantMapper.selectById(id);
        if (merchant == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        AdminMerchantStats product = orEmpty(adminMerchantMapper.selectProductStats(id));
        AdminMerchantStats staff = orEmpty(adminMerchantMapper.countStaff(id));
        AdminMerchantStats coupon = orEmpty(adminMerchantMapper.countCouponTemplates(id));
        AdminMerchantStats order = orEmpty(adminMerchantMapper.selectOrderStats(id));
        AdminMerchantStats verification = orEmpty(adminMerchantMapper.countVerifications(id));
        AdminMerchantStats settlement = orEmpty(adminMerchantMapper.selectPendingSettlement(id));

        return new AdminMerchantDetail(
                merchant.getId(),
                merchant.getName(),
                merchant.getCategory(),
                merchant.getAddress(),
                merchant.getPhone(),
                merchant.getBusinessHours(),
                merchant.getStatus(),
                merchant.getOpenStatus(),
                merchant.getRating(),
                merchant.getCreatedAt(),
                // 覆盖值是「单店设置」的原样快照，null 表示沿用全局；生效值才是结算实际使用的费率
                merchant.getCommissionRate(),
                effectiveCommissionRate(merchant),
                nvl(product.getProductCount()),
                nvl(product.getOnShelfCount()),
                nvl(staff.getStaffCount()),
                nvl(coupon.getCouponTemplateCount()),
                nvl(order.getPaidOrderCount()),
                nvl(verification.getVerifiedOrderCount()),
                nvl(order.getGmv()),
                nvl(settlement.getPendingSettlementAmount()),
                nvl(settlement.getPendingSettlementCount()));
    }

    /**
     * 设置/清除单店佣金率：{@code null} 表示恢复全局配置，返回更新后的详情。
     * <p>
     * 只允许 0-1 且最多 4 位小数（与 {@code merchant_settlement.commission_rate} 的
     * DECIMAL(5,4) 一致），非法值一律 PARAM_ERROR。费率只影响之后生成的账单：
     * 历史账单保存的是生成时实际使用的值，不会被改写。
     * 不需要审批表，操作本身由管理端操作审计日志统一留痕。
     */
    public AdminMerchantDetail adminUpdateCommission(Long id, BigDecimal rate) {
        // 先确认商家存在：UPDATE 受影响行数为 0 也可能是「新值与原值相同」，不能据此判 404
        if (id == null || merchantMapper.selectById(id) == null) {
            throw new BizException(ResultCode.NOT_FOUND, "商家不存在");
        }
        BigDecimal normalized = normalizedCommissionRate(rate);
        merchantMapper.update(null, new LambdaUpdateWrapper<Merchant>()
                .eq(Merchant::getId, id)
                .set(Merchant::getCommissionRate, normalized));
        return adminDetail(id);
    }

    /** 生效佣金率：单店覆盖优先，否则全局配置；全局配置越界时明确报配置错误。 */
    private BigDecimal effectiveCommissionRate(Merchant merchant) {
        if (merchant.getCommissionRate() != null) {
            return merchant.getCommissionRate();
        }
        if (commissionRate == null
                || commissionRate.compareTo(BigDecimal.ZERO) < 0
                || commissionRate.compareTo(BigDecimal.ONE) > 0) {
            throw new BizException(ResultCode.BIZ_ERROR,
                    "佣金率配置 settlement.commission-rate 必须在 0 到 1 之间");
        }
        return commissionRate;
    }

    /**
     * 单店佣金率校验：null 放行（恢复全局），否则必须是 0-1 且最多 4 位小数。
     * 按 4 位小数落库，避免 DECIMAL(5,4) 静默截断后「设置值」与「存储值」不一致。
     */
    private static BigDecimal normalizedCommissionRate(BigDecimal rate) {
        if (rate == null) {
            return null;
        }
        if (rate.compareTo(BigDecimal.ZERO) < 0 || rate.compareTo(BigDecimal.ONE) > 0) {
            throw new BizException(ResultCode.PARAM_ERROR, "佣金率必须在 0 到 1 之间");
        }
        if (rate.stripTrailingZeros().scale() > RATE_SCALE) {
            throw new BizException(ResultCode.PARAM_ERROR, "佣金率最多 4 位小数");
        }
        return rate.setScale(RATE_SCALE, RoundingMode.HALF_UP);
    }

    private static AdminMerchantStats orEmpty(AdminMerchantStats stats) {
        return stats == null ? new AdminMerchantStats() : stats;
    }

    private static long nvl(Long value) {
        return value == null ? 0L : value;
    }

    private static BigDecimal nvl(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /**
     * 管理端商家详情响应。
     * <p>
     * {@code commissionRate} 是单店覆盖值（可为 null，表示沿用全局）；
     * {@code effectiveCommissionRate} 是覆盖值或全局 {@code settlement.commission-rate}，
     * 也就是下一次结算真正会用的费率。统计字段都是当前快照，来自默认库读模型/单表。
     */
    public record AdminMerchantDetail(
            Long id,
            String name,
            String category,
            String address,
            String phone,
            String businessHours,
            Integer status,
            Integer openStatus,
            BigDecimal rating,
            LocalDateTime createdAt,
            BigDecimal commissionRate,
            BigDecimal effectiveCommissionRate,
            long productCount,
            long onShelfCount,
            long staffCount,
            long couponTemplateCount,
            long paidOrderCount,
            long verifiedOrderCount,
            BigDecimal gmv,
            BigDecimal pendingSettlementAmount,
            long pendingSettlementCount) {}
}
