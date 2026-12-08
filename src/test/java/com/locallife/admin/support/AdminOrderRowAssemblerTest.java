package com.locallife.admin.support;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.admin.service.AdminOrderService;
import com.locallife.common.api.PageResult;
import com.locallife.merchant.support.MerchantNameLookup;
import com.locallife.order.readmodel.AdminOrderIndex;
import com.locallife.user.entity.User;
import com.locallife.user.support.UserLookup;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理端订单行装配器的单元测试：批量商家名/用户昵称回填、手机号脱敏与分页元数据。
 */
class AdminOrderRowAssemblerTest {

    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 7, 10, 0);

    private MerchantNameLookup merchantNameLookup;
    private UserLookup userLookup;
    private AdminOrderRowAssembler assembler;

    @BeforeEach
    void setUp() {
        merchantNameLookup = mock(MerchantNameLookup.class);
        userLookup = mock(UserLookup.class);
        assembler = new AdminOrderRowAssembler(merchantNameLookup, userLookup);
    }

    @Test
    @DisplayName("RA-1 正常两行：商家名/昵称/手机号脱敏与全部字段映射")
    void assembleMapsAllFields() {
        AdminOrderIndex first = index("NO1", 5L, 7L, "商品A");
        AdminOrderIndex second = index("NO2", 6L, 8L, "商品B");
        when(merchantNameLookup.lookup(anyCollection(), any()))
                .thenReturn(Map.of(5L, "商家A", 6L, "商家B"));
        when(userLookup.byIds(anyCollection(), any())).thenReturn(Map.of(
                7L, user(7L, "昵称A", "13800138000"),
                8L, user(8L, "昵称B", "13900139000")));

        PageResult<AdminOrderService.AdminOrderRow> result =
                assembler.assemble(page(1, 20, 100, List.of(first, second)));

        assertEquals(List.of(
                row(first, "商家A", "昵称A", "138****8000"),
                row(second, "商家B", "昵称B", "139****9000")), result.records());
        assertEquals(100L, result.total());
        assertEquals(1, result.page());
        assertEquals(20, result.size());
        assertTrue(result.hasMore());
        assertLookupInputs(List.of(first, second));
    }

    @Test
    @DisplayName("RA-2 商家/用户缺失：名称与脱敏为 null，行仍返回")
    void assembleKeepsNullsWhenLookupsMiss() {
        AdminOrderIndex row = index("NO1", 5L, 7L, "商品A");
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());
        when(userLookup.byIds(anyCollection(), any())).thenReturn(Map.of());

        PageResult<AdminOrderService.AdminOrderRow> result =
                assembler.assemble(page(1, 20, 1, List.of(row)));

        AdminOrderService.AdminOrderRow assembled = result.records().get(0);
        assertNull(assembled.merchantName());
        assertNull(assembled.userNickname());
        assertNull(assembled.userPhoneMasked());
        assertEquals("NO1", assembled.orderNo());
    }

    @Test
    @DisplayName("RA-3 空页：records 空、total=0、hasMore=false")
    void assembleEmptyPage() {
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());
        when(userLookup.byIds(anyCollection(), any())).thenReturn(Map.of());

        PageResult<AdminOrderService.AdminOrderRow> result =
                assembler.assemble(page(1, 20, 0, List.of()));

        assertTrue(result.records().isEmpty());
        assertEquals(0L, result.total());
        assertFalse(result.hasMore());
        assertLookupInputs(List.of());
    }

    @Test
    @DisplayName("RA-4 分页元数据：page=2/size=10/total=25 → hasMore=true")
    void assembleKeepsPageMetadata() {
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of(5L, "商家A"));
        when(userLookup.byIds(anyCollection(), any())).thenReturn(Map.of(
                7L, user(7L, "昵称A", "13800138000")));

        PageResult<AdminOrderService.AdminOrderRow> result =
                assembler.assemble(page(2, 10, 25, List.of(index("NO1", 5L, 7L, "商品A"))));

        assertEquals(2, result.page());
        assertEquals(10, result.size());
        assertEquals(25L, result.total());
        assertTrue(result.hasMore());
    }

    @Test
    @DisplayName("RA-5 非 11 位手机号：统一脱敏为 ***")
    void assembleMasksAbnormalPhoneLengths() {
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of(5L, "商家A"));
        when(userLookup.byIds(anyCollection(), any())).thenReturn(Map.of(
                7L, user(7L, "昵称A", "1234567"),
                8L, user(8L, "昵称B", "123456789012")));

        PageResult<AdminOrderService.AdminOrderRow> result = assembler.assemble(page(1, 20, 2, List.of(
                index("NO1", 5L, 7L, "商品A"),
                index("NO2", 5L, 8L, "商品B"))));

        assertEquals("***", result.records().get(0).userPhoneMasked());
        assertEquals("***", result.records().get(1).userPhoneMasked());
    }

    @Test
    @DisplayName("RA-6 merchantId 为 null + 空 Map：不 NPE，merchantName=null")
    void assembleHandlesNullMerchantIdWithEmptyMap() {
        when(merchantNameLookup.lookup(anyCollection(), any())).thenReturn(Map.of());
        when(userLookup.byIds(anyCollection(), any())).thenReturn(Map.of(
                7L, user(7L, "昵称A", "13800138000")));

        PageResult<AdminOrderService.AdminOrderRow> result =
                assembler.assemble(page(1, 20, 1, List.of(index("NO1", null, 7L, "商品A"))));

        AdminOrderService.AdminOrderRow row = result.records().get(0);
        assertNull(row.merchantName());
        assertEquals("NO1", row.orderNo());
        assertEquals("昵称A", row.userNickname());
    }

    // ---------------------------------------------------------------- helpers

    private void assertLookupInputs(List<AdminOrderIndex> expected) {
        ArgumentCaptor<Collection<AdminOrderIndex>> merchantCaptor = rowsCaptor();
        verify(merchantNameLookup).lookup(merchantCaptor.capture(), any());
        assertEquals(expected, List.copyOf(merchantCaptor.getValue()),
                "商家名回填必须收到当前页 records（同一批实例、顺序一致）");
        ArgumentCaptor<Collection<AdminOrderIndex>> userCaptor = rowsCaptor();
        verify(userLookup).byIds(userCaptor.capture(), any());
        assertEquals(expected, List.copyOf(userCaptor.getValue()),
                "用户昵称回填必须收到当前页 records（同一批实例、顺序一致）");
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Collection<AdminOrderIndex>> rowsCaptor() {
        return ArgumentCaptor.forClass(Collection.class);
    }

    private static Page<AdminOrderIndex> page(int current, int size, long total, List<AdminOrderIndex> rows) {
        Page<AdminOrderIndex> page = new Page<>(current, size);
        page.setTotal(total);
        page.setRecords(rows);
        return page;
    }

    private static AdminOrderIndex index(String orderNo, Long merchantId, Long userId, String title) {
        AdminOrderIndex index = new AdminOrderIndex();
        index.setOrderNo(orderNo);
        index.setMerchantId(merchantId);
        index.setUserId(userId);
        index.setProductTitle(title);
        index.setQuantity(2);
        index.setPayAmount(new BigDecimal("100.00"));
        index.setOrderStatus(20);
        index.setRefundStatus(0);
        index.setRefundReason(null);
        index.setPaidAt(PAID_AT);
        index.setVerifiedAt(null);
        index.setRefundedAt(null);
        return index;
    }

    private static User user(long id, String nickname, String phone) {
        User user = new User();
        user.setId(id);
        user.setNickname(nickname);
        user.setPhone(phone);
        return user;
    }

    private static AdminOrderService.AdminOrderRow row(AdminOrderIndex index, String merchantName,
                                                       String nickname, String maskedPhone) {
        return new AdminOrderService.AdminOrderRow(
                index.getOrderNo(), index.getMerchantId(), merchantName, index.getUserId(), nickname,
                maskedPhone, index.getProductTitle(), index.getQuantity(), index.getPayAmount(),
                index.getOrderStatus(), index.getRefundStatus(), index.getRefundReason(),
                index.getPaidAt(), index.getVerifiedAt(), index.getRefundedAt());
    }
}
