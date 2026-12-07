package com.locallife.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.entity.Order;
import com.locallife.order.mapper.OrderMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 用户历史订单搜索。
 * <p>
 * 商家在默认库、订单在分片库，join 会跨数据源，所以搜索一直是「两段查」：
 * 先用商家名换出 merchantId 列表（商家表很小），再在订单分片上过滤。
 * 筛选条件、排序和分页口径全部收在本类，{@link OrderQueryService} 只负责普通列表和详情。
 */
@Service
@RequiredArgsConstructor
public class OrderSearchService {

    private static final Set<Integer> SEARCH_STATUSES = Set.of(10, 20, 30, 40, 50, 60, 70, 80);
    private static final Set<String> SEARCH_SORTS = Set.of("created", "paid");
    private static final int KEYWORD_MAX_LENGTH = 100;
    private static final String DEFAULT_SORT = "created";
    private static final String PAID_SORT = "paid";
    private static final int MERCHANT_ID_LIMIT = 500;

    private final OrderMapper orderMapper;
    private final MerchantMapper merchantMapper;

    /** 历史订单搜索条件。sort 未传时与旧接口的默认值一致，仍是按创建时间倒序。 */
    public record OrderSearchQuery(
            Integer status,
            String keyword,
            String merchantName,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime paidFrom,
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime paidTo,
            String sort) {

        public OrderSearchQuery {
            if (sort == null) {
                sort = DEFAULT_SORT;
            }
        }
    }

    public PageResult<OrderService.OrderSearchItem> searchMyOrders(Long userId, OrderSearchQuery query,
                                                                   PageQuery page) {
        requireSearchFilter(query);
        String kw = plainText(query.keyword());
        String mn = plainText(query.merchantName());
        MerchantFilter filter = resolveMerchantFilter(kw, mn);
        if (filter.none()) {
            return new PageResult<>(List.of(), 0, page.pageNo(), page.sizeNo(), false);
        }
        Page<Order> orders = orderMapper.selectPage(page.toPage(), buildWrapper(userId, query, kw, filter));
        return toSearchResult(orders);
    }

    private void requireSearchFilter(OrderSearchQuery query) {
        if (query.status() != null && !SEARCH_STATUSES.contains(query.status())) {
            throw new BizException(ResultCode.PARAM_ERROR, "订单状态不正确");
        }
        if (!SEARCH_SORTS.contains(query.sort())) {
            throw new BizException(ResultCode.PARAM_ERROR, "排序方式不正确");
        }
        if (query.paidFrom() != null && query.paidTo() != null
                && !query.paidFrom().isBefore(query.paidTo())) {
            throw new BizException(ResultCode.PARAM_ERROR, "支付时间范围不正确");
        }
    }

    /**
     * 商家过滤条件：keyword 命中的商家参与 OR 匹配，merchantName 命中的商家是硬过滤。
     * 两者都要先换成 id，订单分片上才能过滤。
     */
    private MerchantFilter resolveMerchantFilter(String keyword, String merchantName) {
        List<Long> keywordMerchantIds = keyword == null ? List.of() : merchantIdsMatching(keyword);
        List<Long> filterMerchantIds = merchantName == null ? null : merchantIdsMatching(merchantName);
        return new MerchantFilter(keywordMerchantIds, filterMerchantIds);
    }

    private LambdaQueryWrapper<Order> buildWrapper(Long userId, OrderSearchQuery query, String keyword,
                                                   MerchantFilter filter) {
        boolean paidOrder = PAID_SORT.equals(query.sort());
        LambdaQueryWrapper<Order> wrapper = new LambdaQueryWrapper<Order>()
                .eq(Order::getUserId, userId)
                .eq(query.status() != null, Order::getStatus, query.status())
                .in(filter.filterMerchantIds() != null, Order::getMerchantId, filter.filterMerchantIds())
                .ge(query.paidFrom() != null, Order::getPaidAt, query.paidFrom())
                .lt(query.paidTo() != null, Order::getPaidAt, query.paidTo())
                .isNotNull(paidOrder, Order::getPaidAt);
        if (keyword != null) {
            appendKeywordFilter(wrapper, keyword, filter.keywordMerchantIds());
        }
        if (paidOrder) {
            wrapper.orderByDesc(Order::getPaidAt);
        }
        return wrapper.orderByDesc(Order::getCreatedAt).orderByDesc(Order::getId);
    }

    /** 标题模糊匹配，或商家名命中的商家 id 集合命中；两个条件在同一个 AND 分组里。 */
    private void appendKeywordFilter(LambdaQueryWrapper<Order> wrapper, String keyword,
                                     List<Long> keywordMerchantIds) {
        wrapper.and(w -> {
            w.like(Order::getProductTitle, keyword);
            if (!keywordMerchantIds.isEmpty()) {
                w.or().in(Order::getMerchantId, keywordMerchantIds);
            }
        });
    }

    private PageResult<OrderService.OrderSearchItem> toSearchResult(Page<Order> page) {
        Map<Long, String> names = merchantNames(page.getRecords());
        Page<OrderService.OrderSearchItem> out =
                new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(page.getRecords().stream()
                .map(order -> toSearchItem(order, names))
                .toList());
        return PageResult.of(out);
    }

    private String plainText(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        String text = value.trim();
        if (text.length() > KEYWORD_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "搜索关键词过长");
        }
        return text;
    }

    /** 按商家名换 id。商家表在默认库，不在分片范围内；加 cap 防止一次带出过多 id。 */
    private List<Long> merchantIdsMatching(String name) {
        return merchantMapper.selectList(new LambdaQueryWrapper<Merchant>()
                        .select(Merchant::getId)
                        .like(Merchant::getName, name)
                        .last("LIMIT " + MERCHANT_ID_LIMIT))
                .stream().map(Merchant::getId).toList();
    }

    private Map<Long, String> merchantNames(List<Order> orders) {
        if (orders == null || orders.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = orders.stream().map(Order::getMerchantId).distinct().toList();
        return merchantMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Merchant::getId, Merchant::getName));
    }

    private OrderService.OrderSearchItem toSearchItem(Order order, Map<Long, String> names) {
        return new OrderService.OrderSearchItem(order.getOrderNo(), order.getStatus(), order.getProductTitle(),
                names.get(order.getMerchantId()), order.getQuantity(), order.getPayAmount(),
                order.getCreatedAt(), order.getPaidAt(), order.getVerifiedAt());
    }

    /** keyword 命中的商家 id；merchantName 的过滤 id（null 表示不过滤）。 */
    private record MerchantFilter(List<Long> keywordMerchantIds, List<Long> filterMerchantIds) {

        /** merchantName 一个商家都没换出来时，结果必然为空，不必再查订单分片。 */
        boolean none() {
            return filterMerchantIds != null && filterMerchantIds.isEmpty();
        }
    }
}
