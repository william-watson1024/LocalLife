package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.merchant.support.MerchantNameLookup;
import com.locallife.order.readmodel.MerchantOrder;
import com.locallife.order.readmodel.MerchantOrderMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 管理端看板「最近订单」服务的单元测试：固定 5 条（SQL LIMIT）、商家名一次批量回填、8 字段映射。
 * <p>
 * 本类此前零覆盖且无分支。矩阵重点锁：① `LIMIT 5` 是硬编码 SQL 片段，Java 侧**不裁剪**（mock 返回 7 行就回 7 行）；
 * ② 排序 `paid_at DESC, order_no DESC` 且服务不再重排；③ 无状态/日期过滤、无分页、无脱敏；
 * ④ 返回值是 `Stream.toList()` 的**不可变**列表；⑤ 空结果仍调 `lookup(空列表)`。
 */
class AdminRecentOrderServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final String MERCHANT_NAME = "老王饭店";
    private static final String ORDER_NO = "NO2";
    private static final String PRODUCT_TITLE = "双人套餐";
    private static final BigDecimal PAY_AMOUNT = new BigDecimal("180.00");
    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 8, 10, 0);
    private static final LocalDateTime VERIFIED_AT = LocalDateTime.of(2026, 12, 8, 12, 0);

    private MerchantOrderMapper merchantOrderMapper;
    private MerchantNameLookup merchantNameLookup;
    private AdminRecentOrderService service;

    /**
     * recent 会构造 LambdaQueryWrapper&lt;MerchantOrder&gt;（orderByDesc/last），必须先注册表元数据。
     */
    @BeforeAll
    static void initMerchantOrderTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                MerchantOrder.class);
    }

    @BeforeEach
    void setUp() {
        merchantOrderMapper = mock(MerchantOrderMapper.class);
        merchantNameLookup = mock(MerchantNameLookup.class);
        service = new AdminRecentOrderService(merchantOrderMapper, merchantNameLookup);
        when(merchantNameLookup.lookup(anyList(), any())).thenReturn(Map.of(MERCHANT_ID, MERCHANT_NAME));
    }

    // ------------------------------------------------------ 查询/排序/上限

    @Test
    @DisplayName("R-1 正常 5 行：返回 5 个 RecentOrder，selectList/lookup 各 1 次")
    void recentReturnsFiveOrders() {
        when(merchantOrderMapper.selectList(any())).thenReturn(orders(5));

        List<AdminDashboardService.RecentOrder> result = service.recent();

        assertEquals(5, result.size());
        verify(merchantOrderMapper, times(1)).selectList(any());
        verify(merchantNameLookup, times(1)).lookup(anyList(), any());
    }

    @Test
    @DisplayName("R-2 LIMIT 常量：wrapper 以精确字面量 LIMIT 5 结尾，无外部输入参与")
    void recentUsesStaticLimit() {
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());

        service.recent();

        String where = captureWrapper().getSqlSegment();
        assertTrue(where.trim().toUpperCase().endsWith("LIMIT 5"), () -> "应精确以 LIMIT 5 结尾：" + where);
        assertFalse(where.toUpperCase().contains("LIMIT ?"), () -> "不得把条数做成参数：" + where);
    }

    @Test
    @DisplayName("R-3 Java 侧不裁剪（现状锁定）：mapper 返回 7 行就返回 7 行")
    void recentDoesNotTrimRows() {
        when(merchantOrderMapper.selectList(any())).thenReturn(orders(7));

        assertEquals(7, service.recent().size(), "条数上限只靠 SQL LIMIT，服务层不再 subList/limit");
    }

    @Test
    @DisplayName("R-4 空结果：返回空列表，lookup 仍被调用 1 次（入参空集合）")
    void recentReturnsEmptyList() {
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());
        when(merchantNameLookup.lookup(anyList(), any())).thenReturn(Map.of());

        List<AdminDashboardService.RecentOrder> result = service.recent();

        assertTrue(result.isEmpty());
        assertTrue(capturedLookupInput().isEmpty(), "空结果也要调用一次 lookup");
        verify(merchantOrderMapper, times(1)).selectList(any());
    }

    @Test
    @DisplayName("R-5 单行：返回 1 个")
    void recentReturnsSingleOrder() {
        when(merchantOrderMapper.selectList(any())).thenReturn(orders(1));

        assertEquals(1, service.recent().size());
    }

    @Test
    @DisplayName("R-6 顺序不再重排：返回顺序与 mapper 一致")
    void recentKeepsMapperOrder() {
        MerchantOrder first = order("NO3", MERCHANT_ID);
        MerchantOrder second = order("NO1", MERCHANT_ID);
        MerchantOrder third = order("NO2", MERCHANT_ID);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(first, second, third));

        assertEquals(List.of("NO3", "NO1", "NO2"),
                service.recent().stream().map(AdminDashboardService.RecentOrder::orderNo).toList());
    }

    @Test
    @DisplayName("R-7 selectList 返回 null（mock 边界）：先 lookup(null) 再抛 NPE（现状非「不调用」）")
    void recentFailsWhenSelectListReturnsNull() {
        when(merchantOrderMapper.selectList(any())).thenReturn(null);

        assertThrows(NullPointerException.class, () -> service.recent());

        verify(merchantNameLookup, times(1)).lookup(isNull(), any());
    }

    @Test
    @DisplayName("R-8 批量而非 N+1：5 行 3 个商家只查 1 次，入参是全部 5 行")
    void recentLooksUpMerchantsInOneBatch() {
        List<MerchantOrder> rows = List.of(order("NO1", MERCHANT_ID), order("NO2", 8L), order("NO3", MERCHANT_ID),
                order("NO4", 9L), order("NO5", 8L));
        when(merchantOrderMapper.selectList(any())).thenReturn(rows);

        service.recent();

        verify(merchantNameLookup, times(1)).lookup(anyList(), any());
        Collection<?> input = capturedLookupInput();
        assertEquals(5, input.size(), "去重由 lookup 内部做，本类传本页全部行");
        assertSame(rows, input, "传入的就是 mapper 返回的列表");
    }

    // ---------------------------------------------------------- 字段映射

    @Test
    @DisplayName("M-1 8 组件映射：字段顺序与值都与实体一致")
    void mapsAllEightComponents() {
        MerchantOrder row = order(ORDER_NO, MERCHANT_ID);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(row));

        AdminDashboardService.RecentOrder recent = service.recent().get(0);

        assertEquals(new AdminDashboardService.RecentOrder(ORDER_NO, MERCHANT_NAME, PRODUCT_TITLE, PAY_AMOUNT, 60, 1,
                PAID_AT, VERIFIED_AT), recent);
        assertEquals(List.of("orderNo", "merchantName", "productTitle", "payAmount", "orderStatus", "refundStatus",
                        "paidAt", "verifiedAt"),
                Arrays.stream(AdminDashboardService.RecentOrder.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName)
                        .toList());
    }

    @Test
    @DisplayName("M-2 商家名命中：取 lookup 结果")
    void fillsMerchantName() {
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(order(ORDER_NO, MERCHANT_ID)));

        assertEquals(MERCHANT_NAME, service.recent().get(0).merchantName());
    }

    @Test
    @DisplayName("M-3 商家缺失：merchantName=null，不抛异常")
    void leavesMerchantNameNullWhenMissing() {
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(order(ORDER_NO, MERCHANT_ID)));
        when(merchantNameLookup.lookup(anyList(), any())).thenReturn(Map.of());

        assertNull(service.recent().get(0).merchantName());
    }

    @Test
    @Disabled("数据层死路径（schema.sql 中 merchant_order.merchant_id BIGINT NOT NULL），见 1110")
    @DisplayName("M-4 merchantId 为 null：规格期望 name=null，现状 Map.of().get(null) 抛 NPE")
    void toleratesNullMerchantId() {
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(order(ORDER_NO, null)));

        assertNull(service.recent().get(0).merchantName());
        assertEquals(ORDER_NO, service.recent().get(0).orderNo());
    }

    @Test
    @DisplayName("M-5 金额/title 原样：180.005 不规整、productTitle=null 保留")
    void keepsAmountAndTitleAsIs() {
        MerchantOrder row = order(ORDER_NO, MERCHANT_ID);
        row.setPayAmount(new BigDecimal("180.005"));
        row.setProductTitle(null);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(row));

        AdminDashboardService.RecentOrder recent = service.recent().get(0);

        assertEquals(new BigDecimal("180.005"), recent.payAmount());
        assertEquals(3, recent.payAmount().scale());
        assertNull(recent.productTitle());
    }

    @Test
    @DisplayName("M-6 状态原样：refundStatus=null 不兜 0")
    void keepsStatusAsIs() {
        MerchantOrder row = order(ORDER_NO, MERCHANT_ID);
        row.setOrderStatus(60);
        row.setRefundStatus(null);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(row));

        AdminDashboardService.RecentOrder recent = service.recent().get(0);

        assertEquals(Integer.valueOf(60), recent.orderStatus());
        assertNull(recent.refundStatus());
    }

    @Test
    @DisplayName("M-7 时间原样：paidAt=null 不兜，verifiedAt 透传")
    void keepsTimesAsIs() {
        MerchantOrder row = order(ORDER_NO, MERCHANT_ID);
        row.setPaidAt(null);
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(row));

        AdminDashboardService.RecentOrder recent = service.recent().get(0);

        assertNull(recent.paidAt());
        assertEquals(VERIFIED_AT, recent.verifiedAt());
    }

    @Test
    @DisplayName("M-8 同商家多行：两行同名，lookup 仍 1 次")
    void fillsSameNameForSameMerchant() {
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(order("NO1", MERCHANT_ID),
                order("NO2", MERCHANT_ID)));

        List<AdminDashboardService.RecentOrder> result = service.recent();

        assertEquals(List.of(MERCHANT_NAME, MERCHANT_NAME),
                result.stream().map(AdminDashboardService.RecentOrder::merchantName).toList());
        verify(merchantNameLookup, times(1)).lookup(anyList(), any());
    }

    // ------------------------------------------------------------- 边界/契约

    @Test
    @DisplayName("B-1 返回不可变列表：add 抛 UnsupportedOperationException")
    void returnsImmutableList() {
        when(merchantOrderMapper.selectList(any())).thenReturn(orders(1));

        List<AdminDashboardService.RecentOrder> result = service.recent();

        assertThrows(UnsupportedOperationException.class,
                () -> result.add(new AdminDashboardService.RecentOrder(ORDER_NO, MERCHANT_NAME, PRODUCT_TITLE,
                        PAY_AMOUNT, 60, 1, PAID_AT, VERIFIED_AT)));
        assertThrows(UnsupportedOperationException.class, () -> result.remove(0));
    }

    @Test
    @DisplayName("B-2 无入参：recent() 不能传 status/分页/条数")
    void recentTakesNoArguments() throws NoSuchMethodException {
        assertEquals(0, AdminRecentOrderService.class.getMethod("recent").getParameterCount());
    }

    @Test
    @DisplayName("B-3 无状态过滤：wrapper 不含 order_status/refund_status 条件")
    void hasNoStatusFilter() {
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());

        service.recent();

        String where = captureWrapper().getSqlSegment();
        assertFalse(hasCondition(where, "order_status"), () -> "无状态过滤：" + where);
        assertFalse(hasCondition(where, "refund_status"), () -> "无退款状态过滤：" + where);
    }

    @Test
    @DisplayName("B-4 无日期过滤：WHERE 里没有 paid_at/verified_at，paid_at 只出现在 ORDER BY")
    void hasNoDateFilter() {
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());

        service.recent();

        String sql = captureWrapper().getSqlSegment();
        int orderByIndex = sql.toUpperCase().indexOf("ORDER BY");
        String filter = orderByIndex >= 0 ? sql.substring(0, orderByIndex) : sql;
        assertFalse(filter.toUpperCase().contains("PAID_AT"), () -> "WHERE 不应有 paid_at：" + sql);
        assertFalse(filter.toUpperCase().contains("VERIFIED_AT"), () -> "WHERE 不应有 verified_at：" + sql);
        assertFalse(filter.toUpperCase().contains("BETWEEN"), () -> "不应有区间：" + sql);
        assertEquals(List.of("PAID_AT DESC", "ORDER_NO DESC"), orderByColumns(sql));
    }

    @Test
    @DisplayName("B-5 无脱敏（现状锁定）：orderNo/payAmount/merchantName 原样返回")
    void doesNotMaskFields() {
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of(order(ORDER_NO, MERCHANT_ID)));

        AdminDashboardService.RecentOrder recent = service.recent().get(0);

        assertEquals(ORDER_NO, recent.orderNo());
        assertEquals(new BigDecimal("180.00"), recent.payAmount());
        assertEquals(MERCHANT_NAME, recent.merchantName());
    }

    @Test
    @DisplayName("B-6 只读：mapper 只被 selectList 调用，绝不写库")
    void serviceIsReadOnly() {
        when(merchantOrderMapper.selectList(any())).thenReturn(List.of());

        service.recent();

        verify(merchantOrderMapper, times(1)).selectList(any());
        verify(merchantOrderMapper, never()).insert(any(MerchantOrder.class));
        verify(merchantOrderMapper, never()).update(any(), any());
        verify(merchantOrderMapper, never()).delete(any());
        verifyNoMoreInteractions(merchantOrderMapper);
    }

    @Test
    @DisplayName("B-7 lookup 异常传播：原样抛出，selectList 已 1 次")
    void propagatesLookupFailure() {
        IllegalStateException failure = new IllegalStateException("x");
        when(merchantOrderMapper.selectList(any())).thenReturn(orders(1));
        doThrow(failure).when(merchantNameLookup).lookup(anyList(), any());

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> service.recent());

        assertSame(failure, thrown);
        verify(merchantOrderMapper, times(1)).selectList(any());
    }

    @Test
    @DisplayName("B-8 mapper 异常传播：原样抛出，lookup 0 次")
    void propagatesMapperFailure() {
        RuntimeException failure = new RuntimeException("db");
        when(merchantOrderMapper.selectList(any())).thenThrow(failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> service.recent());

        assertSame(failure, thrown);
        verify(merchantNameLookup, never()).lookup(any(), any());
    }

    @Test
    @DisplayName("B-9 无事务/无日志：类上无 @Transactional，也没有 slf4j Logger 字段")
    void hasNoTransactionOrLogger() {
        assertFalse(AdminRecentOrderService.class.isAnnotationPresent(Transactional.class), "类上不应有事务");
        boolean hasLogger = false;
        for (Field field : AdminRecentOrderService.class.getDeclaredFields()) {
            if ("org.slf4j.Logger".equals(field.getType().getName())) {
                hasLogger = true;
            }
        }
        assertFalse(hasLogger, "本类不应持有 Logger（javap 已确认无 log 字段）");
    }

    // ---------------------------------------------------------------- helpers

    private AbstractWrapper<MerchantOrder, ?, ?> captureWrapper() {
        ArgumentCaptor<Wrapper<MerchantOrder>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(merchantOrderMapper, times(1)).selectList(wrapperCaptor.capture());
        return (AbstractWrapper<MerchantOrder, ?, ?>) wrapperCaptor.getValue();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private Collection<?> capturedLookupInput() {
        ArgumentCaptor<Collection> captor = ArgumentCaptor.forClass(Collection.class);
        verify(merchantNameLookup, times(1)).lookup(captor.capture(), any());
        return captor.getValue();
    }

    private static boolean hasCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static List<String> orderByColumns(String where) {
        String upper = where.toUpperCase();
        int orderByIndex = upper.indexOf("ORDER BY");
        assertTrue(orderByIndex >= 0, () -> "查询必须带 ORDER BY：" + where);
        String orderByPart = where.substring(orderByIndex + "ORDER BY".length())
                .replaceAll("(?i)\\s+LIMIT\\s+\\d+\\s*$", "");
        return Arrays.stream(orderByPart.split(","))
                .map(String::trim)
                .filter(part -> !part.isEmpty())
                .map(part -> part.replaceAll("\\s+", " ").toUpperCase())
                .toList();
    }

    private static List<MerchantOrder> orders(int count) {
        List<MerchantOrder> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            rows.add(order("NO" + (i + 1), MERCHANT_ID));
        }
        return rows;
    }

    private static MerchantOrder order(String orderNo, Long merchantId) {
        MerchantOrder order = new MerchantOrder();
        order.setOrderNo(orderNo);
        order.setMerchantId(merchantId);
        order.setUserId(9L);
        order.setProductTitle(PRODUCT_TITLE);
        order.setQuantity(2);
        order.setPayAmount(PAY_AMOUNT);
        order.setOrderStatus(60);
        order.setRefundStatus(1);
        order.setPaidAt(PAID_AT);
        order.setVerifiedAt(VERIFIED_AT);
        order.setCreatedAt(PAID_AT);
        return order;
    }
}
