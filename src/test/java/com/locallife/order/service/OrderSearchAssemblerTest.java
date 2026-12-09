package com.locallife.order.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.common.api.PageResult;
import com.locallife.common.merchant.MerchantDirectory;
import com.locallife.order.entity.Order;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 订单搜索装配的单元测试：商家名 → merchantId 过滤条件，以及分页结果里 merchantId → 商家名回填。
 * <p>
 * 矩阵重点锁：① `resolve` **只判 null 不判空白**（`""` / `"  "` 也会跨模块换 id）；
 * ② `MerchantFilter.none()` 只在「传了 merchantName 但一个都没匹配上」时为 true，`resolve(null,null)` 为 false；
 * ③ `toResult` 空页 0 次 findAll、正常页 ids 去重后 1 次；④ 9 字段映射与分页元信息保留；⑤ null page → NPE。
 */
class OrderSearchAssemblerTest {

    private static final Long MERCHANT_ID = 5L;
    private static final Long OTHER_MERCHANT_ID = 8L;
    private static final String KEYWORD = "老王";
    private static final String ORDER_NO = "NO1";
    private static final BigDecimal PAY_AMOUNT = new BigDecimal("68.00");
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);

    private MerchantDirectory merchantDirectory;
    private OrderSearchAssembler assembler;

    @BeforeEach
    void setUp() {
        merchantDirectory = mock(MerchantDirectory.class);
        assembler = new OrderSearchAssembler(merchantDirectory);
    }

    @Test
    @DisplayName("O-1 两个条件都空：keywordMerchantIds=[]、filterMerchantIds=null、none=false，0 次换 id")
    void resolvesEmptyFilter() {
        OrderSearchAssembler.MerchantFilter filter = assembler.resolve(null, null);

        assertEquals(List.of(), filter.keywordMerchantIds());
        assertNull(filter.filterMerchantIds());
        assertFalse(filter.none());
        verifyNoInteractions(merchantDirectory);
    }

    @Test
    @DisplayName("O-2 只传 keyword：只换 keyword 的 id，filterMerchantIds 留 null，none=false")
    void resolvesKeywordOnly() {
        when(merchantDirectory.idsByName(KEYWORD)).thenReturn(List.of(MERCHANT_ID));

        OrderSearchAssembler.MerchantFilter filter = assembler.resolve(KEYWORD, null);

        assertEquals(List.of(MERCHANT_ID), filter.keywordMerchantIds());
        assertNull(filter.filterMerchantIds());
        assertFalse(filter.none());
        verify(merchantDirectory, times(1)).idsByName(KEYWORD);
    }

    @Test
    @DisplayName("O-3 只传 merchantName：命中 none=false；一个都没命中 filterMerchantIds=[] 且 none=true")
    void resolvesMerchantNameOnly() {
        when(merchantDirectory.idsByName(KEYWORD)).thenReturn(List.of(MERCHANT_ID));
        when(merchantDirectory.idsByName("不存在的店")).thenReturn(List.of());

        OrderSearchAssembler.MerchantFilter hit = assembler.resolve(null, KEYWORD);
        assertEquals(List.of(MERCHANT_ID), hit.filterMerchantIds());
        assertFalse(hit.none());

        OrderSearchAssembler.MerchantFilter miss = assembler.resolve(null, "不存在的店");
        assertEquals(List.of(), miss.filterMerchantIds());
        assertTrue(miss.none(), "merchantName 一个都没匹配上 → 结果必然为空");
        verify(merchantDirectory, times(1)).idsByName("不存在的店");
    }

    @Test
    @DisplayName("O-4 空白字符串仍会换 id：idsByName 调 2 次且参数原样，merchantName 为空 → none=true")
    void resolvesBlankStringsAnyway() {
        when(merchantDirectory.idsByName(anyString())).thenReturn(List.of());

        OrderSearchAssembler.MerchantFilter filter = assembler.resolve("", "  ");

        ArgumentCaptor<String> nameCaptor = ArgumentCaptor.forClass(String.class);
        verify(merchantDirectory, times(2)).idsByName(nameCaptor.capture());
        assertEquals(List.of("", "  "), nameCaptor.getAllValues());
        assertEquals(List.of(), filter.keywordMerchantIds());
        assertEquals(List.of(), filter.filterMerchantIds());
        assertTrue(filter.none());
    }

    @Test
    @DisplayName("O-5 结果组装：9 字段映射 + 分页元信息保留，findAll 1 次（ids 去重）")
    void mapsPageResults() {
        Order first = order(ORDER_NO, MERCHANT_ID);
        Order second = order("NO2", OTHER_MERCHANT_ID);
        Page<Order> page = page(2, 10, 35, List.of(first, second));
        when(merchantDirectory.findAll(any())).thenReturn(Map.of(
                MERCHANT_ID, snapshot(MERCHANT_ID, "老王"),
                OTHER_MERCHANT_ID, snapshot(OTHER_MERCHANT_ID, "小李")));

        PageResult<OrderService.OrderSearchItem> result = assembler.toResult(page);

        assertEquals(2, result.page());
        assertEquals(10, result.size());
        assertEquals(35L, result.total());
        assertTrue(result.hasMore());
        assertEquals(2, result.records().size());
        assertEquals(new OrderService.OrderSearchItem(ORDER_NO, 60, "双人套餐", "老王", 2, PAY_AMOUNT, CREATED_AT,
                CREATED_AT, CREATED_AT), result.records().get(0));
        assertEquals("小李", result.records().get(1).merchantName());
        verify(merchantDirectory, times(1)).findAll(any());
        assertEquals(Set.of(MERCHANT_ID, OTHER_MERCHANT_ID), capturedIds());
    }

    @Test
    @DisplayName("O-6 空页：0 次 findAll，返回空 PageResult")
    void mapsEmptyPage() {
        PageResult<OrderService.OrderSearchItem> result = assembler.toResult(page(1, 20, 0, List.of()));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        verify(merchantDirectory, never()).findAll(any());
    }

    @Test
    @DisplayName("O-7 page 为 null：抛 NPE，0 次 findAll")
    void failsOnNullPage() {
        assertThrows(NullPointerException.class, () -> assembler.toResult(null));

        verifyNoInteractions(merchantDirectory);
    }

    // ---------------------------------------------------------------- helpers

    @SuppressWarnings("unchecked")
    private Set<Long> capturedIds() {
        ArgumentCaptor<Collection<Long>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(merchantDirectory, times(1)).findAll(captor.capture());
        return new HashSet<>(captor.getValue());
    }

    private static MerchantDirectory.MerchantSnapshot snapshot(Long id, String name) {
        return new MerchantDirectory.MerchantSnapshot(id, name, "中山路1号", "13800000000", "10:00-22:00", 1, 1);
    }

    private static Order order(String orderNo, Long merchantId) {
        Order order = new Order();
        order.setOrderNo(orderNo);
        order.setUserId(9L);
        order.setMerchantId(merchantId);
        order.setProductTitle("双人套餐");
        order.setQuantity(2);
        order.setPayAmount(PAY_AMOUNT);
        order.setStatus(60);
        order.setCreatedAt(CREATED_AT);
        order.setPaidAt(CREATED_AT);
        order.setVerifiedAt(CREATED_AT);
        return order;
    }

    private static Page<Order> page(long current, long size, long total, List<Order> records) {
        Page<Order> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(records);
        return page;
    }
}
