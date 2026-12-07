package com.locallife.coupon.service;

import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.entity.UserCoupon;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 券列表的展示字段回填：券名、商家名。
 * <p>
 * 券模板和商家都在默认库，券在分片库，跨库 join 不可用，所以只能分页取券后批量回填。
 * 列表与“我的券”共用这里的批量查询，保证缺名称时的兜底口径一致。
 */
@Component
@RequiredArgsConstructor
class CouponDisplayAssembler {

    private final CouponTemplateMapper templateMapper;
    private final MerchantDirectory merchantDirectory;

    /** 券中心列表：只回填商家名，券名就是模板本身。 */
    void fillMerchantNames(List<CouponTemplate> templates) {
        List<Long> merchantIds = templates.stream().map(CouponTemplate::getMerchantId)
                .filter(Objects::nonNull).distinct().toList();
        if (merchantIds.isEmpty()) return;
        Map<Long, String> names = merchantNames(merchantIds);
        templates.forEach(tpl -> tpl.setMerchantName(names.get(tpl.getMerchantId())));
    }

    /** 我的券：按 templateId 批量补券名，按 merchantId 批量补商家名。 */
    void fillUserCoupons(List<UserCoupon> coupons) {
        if (coupons.isEmpty()) return;
        List<Long> templateIds = coupons.stream().map(UserCoupon::getTemplateId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, CouponTemplate> templates = templateIds.isEmpty() ? Map.of()
                : templateMapper.selectByIds(templateIds).stream()
                .collect(Collectors.toMap(CouponTemplate::getId, Function.identity()));
        List<Long> merchantIds = coupons.stream().map(UserCoupon::getMerchantId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> names = merchantIds.isEmpty() ? Map.of() : merchantNames(merchantIds);
        for (UserCoupon coupon : coupons) {
            CouponTemplate tpl = templates.get(coupon.getTemplateId());
            if (tpl != null) coupon.setTitle(tpl.getTitle());
            if (coupon.getMerchantId() != null) {
                coupon.setMerchantName(names.get(coupon.getMerchantId()));
            }
        }
    }

    private Map<Long, String> merchantNames(List<Long> merchantIds) {
        Map<Long, String> names = new HashMap<>();
        for (MerchantDirectory.MerchantSnapshot merchant : merchantDirectory.findAll(merchantIds).values()) {
            names.put(merchant.id(), merchant.name());
        }
        return names;
    }
}
