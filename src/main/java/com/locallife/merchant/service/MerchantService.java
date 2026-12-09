package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

@Service
@RequiredArgsConstructor
public class MerchantService {

    private final MerchantMapper merchantMapper;
    private final ProductMapper productMapper;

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

    /**
     * 入驻待审核列表：只查 {@code audit_status=0}，新提交的在前（id DESC）。
     * 不加关键词过滤：待审核队列本来就短，管理员按提交顺序处理即可。
     */
    public PageResult<Merchant> pendingAudit(PageQuery page) {
        return PageResult.of(merchantMapper.selectPage(page.toPage(),
                new LambdaQueryWrapper<Merchant>()
                        .eq(Merchant::getAuditStatus, Merchant.AUDIT_PENDING)
                        .orderByDesc(Merchant::getId)));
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

}
