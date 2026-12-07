package com.locallife.coupon.task;

import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.coupon.entity.CouponTemplate;
import com.locallife.coupon.mapper.CouponTemplateMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 运营后台发券视图里的“人话”展示：商家名与券名。
 * <p>
 * 任务行只存 merchantId/templateId，列表与详情都要批量回填名称；缺名称时的兜底文案
 * 也集中在这里，避免列表和详情各写一套。
 */
@Component
@RequiredArgsConstructor
class CouponTaskDisplayNames {

    private final MerchantDirectory merchantDirectory;
    private final CouponTemplateMapper templateMapper;

    /** 列表批量回填：一次查商家，返回 merchantId -> 展示名。 */
    Map<Long, String> merchantNames(List<CouponTask> tasks) {
        List<Long> ids = tasks.stream().map(CouponTask::getMerchantId)
                .filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        Map<Long, String> result = new HashMap<>(ids.size());
        for (MerchantDirectory.MerchantSnapshot merchant : merchantDirectory.findAll(ids).values()) {
            result.put(merchant.id(), StringUtils.hasText(merchant.name())
                    ? merchant.name() : "商家 #" + merchant.id());
        }
        return result;
    }

    /** 列表批量回填：一次查券模板，返回 templateId -> 展示名。 */
    Map<Long, String> templateTitles(List<CouponTask> tasks) {
        List<Long> ids = tasks.stream().map(CouponTask::getTemplateId)
                .filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return Map.of();
        Map<Long, String> result = new HashMap<>(ids.size());
        for (CouponTemplate template : templateMapper.selectByIds(ids)) {
            result.put(template.getId(), StringUtils.hasText(template.getTitle())
                    ? template.getTitle() : "券 #" + template.getId());
        }
        return result;
    }

    /** 详情单查：商家不存在时仍给出可读的占位名。 */
    String merchantName(Long merchantId) {
        if (merchantId == null) return "商家 #-";
        MerchantDirectory.MerchantSnapshot merchant = merchantDirectory.find(merchantId);
        return merchant == null || !StringUtils.hasText(merchant.name())
                ? "商家 #" + merchantId : merchant.name();
    }

    /** 详情单查：模板不存在时仍给出可读的占位名。 */
    String templateTitle(Long templateId) {
        if (templateId == null) return "券 #-";
        CouponTemplate template = templateMapper.selectById(templateId);
        return template == null || !StringUtils.hasText(template.getTitle())
                ? "券 #" + templateId : template.getTitle();
    }
}
