package com.locallife.common.merchant;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 商家目录：业务模块只读商家基础信息时的统一查询口。
 * <p>
 * 接口放在 common，实现由 merchant 提供。product / order / coupon 依赖本接口而不是
 * merchant 的实体和 Mapper，避免各业务模块反向依赖 merchant。
 */
public interface MerchantDirectory {

    /** 商家不存在返回 null。 */
    MerchantSnapshot find(Long merchantId);

    /** 批量查商家，返回 id → 快照；空入参返回空 Map。 */
    Map<Long, MerchantSnapshot> findAll(Collection<Long> merchantIds);

    /** 按商家名模糊匹配 id，最多 500 条。 */
    List<Long> idsByName(String name);

    /**
     * 商家基础信息快照。
     * <p>
     * 只读，字段够下单/券详情/订单搜索使用；状态字段由调用方自行判断。
     */
    record MerchantSnapshot(
            Long id,
            String name,
            String address,
            String phone,
            String businessHours,
            Integer status,
            Integer openStatus) {}
}
