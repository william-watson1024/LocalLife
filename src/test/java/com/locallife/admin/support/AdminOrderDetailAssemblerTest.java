package com.locallife.admin.support;

import com.locallife.admin.service.AdminOrderService;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.order.entity.OrderItem;
import com.locallife.order.readmodel.AdminOrderIndex;
import com.locallife.order.support.OrderItemJson;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 管理端订单详情装配器的单元测试：商家/用户单条回填、订单项解析与空明细的 legacy 兜底。
 */
class AdminOrderDetailAssemblerTest {

    private static final String ORDER_NO = "NO";
    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 7, 10, 0);

    private MerchantMapper merchantMapper;
    private UserMapper userMapper;
    private OrderItemJson orderItemJson;
    private AdminOrderDetailAssembler assembler;

    @BeforeEach
    void setUp() {
        merchantMapper = mock(MerchantMapper.class);
        userMapper = mock(UserMapper.class);
        orderItemJson = mock(OrderItemJson.class);
        assembler = new AdminOrderDetailAssembler(merchantMapper, userMapper, orderItemJson);
    }

    @Test
    @DisplayName("DA-1 完整详情：商家/用户/items 回填，原价与优惠固定 null")
    void assembleMapsFullDetail() {
        AdminOrderIndex index = index("[]");
        Merchant merchant = merchant("商家A");
        User user = user("昵称A", "13800138000");
        List<OrderItem> items = List.of(
                new OrderItem(1L, "商品A", new BigDecimal("50.00"), 2, new BigDecimal("100.00")),
                new OrderItem(2L, "商品B", new BigDecimal("10.00"), 1, new BigDecimal("10.00")));
        when(merchantMapper.selectById(5L)).thenReturn(merchant);
        when(userMapper.selectById(7L)).thenReturn(user);
        when(orderItemJson.read("[]")).thenReturn(items);

        AdminOrderService.AdminOrderDetail detail = assembler.assemble(index);

        assertEquals(new AdminOrderService.AdminOrderDetail(
                ORDER_NO, 5L, "商家A", 7L, "昵称A", "138****8000", "商品", 2,
                null, null, new BigDecimal("100.00"), 20, 1, "原因",
                PAID_AT, null, null, items), detail);
        assertNull(detail.originalAmount());
        assertNull(detail.discountAmount());
        assertSame(items, detail.items());
        verify(merchantMapper).selectById(5L);
        verify(userMapper).selectById(7L);
    }

    @ParameterizedTest(name = "readResult={0}, quantity={1}, payAmount={2}")
    @MethodSource("fallbackCases")
    @DisplayName("DA-2 明细为空/解析失败：legacy 兜底 quantity 下限 1、price/amount 取实付")
    void assembleFallsBackToLegacyItems(List<OrderItem> readResult, Integer quantity, BigDecimal payAmount,
                                        int expectedQuantity, String expectedAmount) {
        AdminOrderIndex index = index("[]");
        index.setQuantity(quantity);
        index.setPayAmount(payAmount);
        when(merchantMapper.selectById(5L)).thenReturn(merchant("商家A"));
        when(userMapper.selectById(7L)).thenReturn(user("昵称A", "13800138000"));
        when(orderItemJson.read(any())).thenReturn(readResult);

        AdminOrderService.AdminOrderDetail detail = assembler.assemble(index);

        assertEquals(1, detail.items().size());
        OrderItem item = detail.items().get(0);
        assertNull(item.productId());
        assertEquals("商品", item.productTitle());
        assertEquals(Integer.valueOf(expectedQuantity), item.quantity());
        assertEquals(0, item.price().compareTo(new BigDecimal(expectedAmount)));
        assertEquals(0, item.amount().compareTo(new BigDecimal(expectedAmount)));
        assertEquals(payAmount, detail.payAmount());
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(orderItemJson).read(jsonCaptor.capture());
        assertEquals("[]", jsonCaptor.getValue(), "必须把原始 itemsJson 交给 OrderItemJson.read");
    }

    @Test
    @DisplayName("DA-3 merchantId/userId 为 null：不查商家/用户，明细走 legacy")
    void assembleSkipsLookupsWhenIdsMissing() {
        AdminOrderIndex index = index(null);
        index.setMerchantId(null);
        index.setUserId(null);

        AdminOrderService.AdminOrderDetail detail = assembler.assemble(index);

        assertNull(detail.merchantName());
        assertNull(detail.userNickname());
        assertNull(detail.userPhoneMasked());
        assertEquals(1, detail.items().size());
        verifyNoInteractions(merchantMapper, userMapper);
    }

    @Test
    @DisplayName("DA-4 商家/用户查不到：名称为 null，不抛异常")
    void assembleKeepsNullsWhenLookupsMiss() {
        AdminOrderIndex index = index("[]");
        when(merchantMapper.selectById(5L)).thenReturn(null);
        when(userMapper.selectById(7L)).thenReturn(null);
        when(orderItemJson.read(any())).thenReturn(List.of());

        AdminOrderService.AdminOrderDetail detail = assembler.assemble(index);

        assertNull(detail.merchantName());
        assertNull(detail.userNickname());
        assertNull(detail.userPhoneMasked());
        assertEquals(1, detail.items().size());
    }

    // ---------------------------------------------------------------- helpers

    private static AdminOrderIndex index(String itemsJson) {
        AdminOrderIndex index = new AdminOrderIndex();
        index.setOrderNo(ORDER_NO);
        index.setMerchantId(5L);
        index.setUserId(7L);
        index.setProductTitle("商品");
        index.setQuantity(2);
        index.setPayAmount(new BigDecimal("100.00"));
        index.setOrderStatus(20);
        index.setRefundStatus(1);
        index.setRefundReason("原因");
        index.setItemsJson(itemsJson);
        index.setPaidAt(PAID_AT);
        return index;
    }

    private static Merchant merchant(String name) {
        Merchant merchant = new Merchant();
        merchant.setId(5L);
        merchant.setName(name);
        return merchant;
    }

    private static User user(String nickname, String phone) {
        User user = new User();
        user.setId(7L);
        user.setNickname(nickname);
        user.setPhone(phone);
        return user;
    }

    private static Stream<Arguments> fallbackCases() {
        return Stream.of(
                Arguments.of(List.of(), 0, new BigDecimal("100.00"), 1, "100.00"),
                Arguments.of(List.of(), null, null, 1, "0"));
    }
}
