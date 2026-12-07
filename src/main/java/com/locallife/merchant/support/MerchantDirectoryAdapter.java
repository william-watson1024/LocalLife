package com.locallife.merchant.support;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link MerchantDirectory} 的 merchant 侧实现。
 * <p>
 * 商家查询统一收在这里：按 id、按批次、按名称换 id，都只读 merchant 表。
 */
@Component
@RequiredArgsConstructor
public class MerchantDirectoryAdapter implements MerchantDirectory {

    /** 名称换 id 的上限：商家表很小，限制结果数避免一次搜出整张表。 */
    private static final int NAME_MATCH_LIMIT = 500;

    private final MerchantMapper merchantMapper;

    @Override
    public MerchantSnapshot find(Long merchantId) {
        Merchant merchant = merchantId == null ? null : merchantMapper.selectById(merchantId);
        return merchant == null ? null : toSnapshot(merchant);
    }

    @Override
    public Map<Long, MerchantSnapshot> findAll(Collection<Long> merchantIds) {
        if (merchantIds == null || merchantIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, MerchantSnapshot> result = new HashMap<>(merchantIds.size());
        for (Merchant merchant : merchantMapper.selectByIds(merchantIds)) {
            result.put(merchant.getId(), toSnapshot(merchant));
        }
        return result;
    }

    @Override
    public List<Long> idsByName(String name) {
        if (name == null || name.isBlank()) {
            return List.of();
        }
        return merchantMapper.selectList(new LambdaQueryWrapper<Merchant>()
                        .select(Merchant::getId)
                        .like(Merchant::getName, name)
                        .last("LIMIT " + NAME_MATCH_LIMIT))
                .stream().map(Merchant::getId).toList();
    }

    private static MerchantSnapshot toSnapshot(Merchant merchant) {
        return new MerchantSnapshot(
                merchant.getId(),
                merchant.getName(),
                merchant.getAddress(),
                merchant.getPhone(),
                merchant.getBusinessHours(),
                merchant.getStatus(),
                merchant.getOpenStatus());
    }
}
