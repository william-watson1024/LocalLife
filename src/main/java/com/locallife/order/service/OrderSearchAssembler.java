package com.locallife.order.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageResult;
import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.order.entity.Order;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 历史订单搜索的商家换 id 与结果组装。
 * <p>
 * 商家在默认库、订单在分片库，join 会跨数据源，所以搜索一直是「两段查」：
 * 这里负责把商家名换出 merchantId 列表（商家表很小，加 cap 防止一次带出过多 id），
 * 以及把分页结果里的 merchantId 批量换回商家名。查询条件构造与分页仍在
 * {@link OrderSearchService}。
 */
@Service
@RequiredArgsConstructor
public class OrderSearchAssembler {

    private final MerchantDirectory merchantDirectory;

    /** keyword 命中的商家 id；merchantName 的过滤 id（null 表示不过滤）。 */
    public record MerchantFilter(List<Long> keywordMerchantIds, List<Long> filterMerchantIds) {

        /** merchantName 一个商家都没换出来时，结果必然为空，不必再查订单分片。 */
        public boolean none() {
            return filterMerchantIds != null && filterMerchantIds.isEmpty();
        }
    }

    /**
     * 商家过滤条件：keyword 命中的商家参与 OR 匹配，merchantName 命中的商家是硬过滤。
     * 两者都要先换成 id，订单分片上才能过滤。
     */
    public MerchantFilter resolve(String keyword, String merchantName) {
        List<Long> keywordMerchantIds = keyword == null ? List.of() : merchantIdsMatching(keyword);
        List<Long> filterMerchantIds = merchantName == null ? null : merchantIdsMatching(merchantName);
        return new MerchantFilter(keywordMerchantIds, filterMerchantIds);
    }

    /** 分页结果转搜索项：商家名一次批量取，避免每单各查一次。 */
    public PageResult<OrderService.OrderSearchItem> toResult(Page<Order> page) {
        Map<Long, String> names = merchantNames(page.getRecords());
        Page<OrderService.OrderSearchItem> out =
                new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(page.getRecords().stream()
                .map(order -> toSearchItem(order, names))
                .toList());
        return PageResult.of(out);
    }

    /** 按商家名换 id。商家表在默认库，不在分片范围内。 */
    private List<Long> merchantIdsMatching(String name) {
        return merchantDirectory.idsByName(name);
    }

    private Map<Long, String> merchantNames(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = orders.stream().map(Order::getMerchantId).distinct().toList();
        return merchantDirectory.findAll(ids).values().stream()
                .collect(Collectors.toMap(MerchantDirectory.MerchantSnapshot::id,
                        MerchantDirectory.MerchantSnapshot::name));
    }

    private OrderService.OrderSearchItem toSearchItem(Order order, Map<Long, String> names) {
        return new OrderService.OrderSearchItem(order.getOrderNo(), order.getStatus(),
                order.getProductTitle(), names.get(order.getMerchantId()), order.getQuantity(),
                order.getPayAmount(), order.getCreatedAt(), order.getPaidAt(),
                order.getVerifiedAt());
    }
}
