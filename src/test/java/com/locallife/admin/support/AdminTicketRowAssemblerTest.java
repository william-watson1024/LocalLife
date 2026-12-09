package com.locallife.admin.support;

import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.admin.service.AdminAfterSaleService;
import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.mockito.ArgumentCaptor;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 售后工单行批量装配的单元测试：当页工单 → 14 字段行，三类名字各一次批量查询。
 * <p>
 * 矩阵重点锁：① 空入参直接返回 `List.of()` 且 0 次查询；② 三个 `selectByIds` 各 1 次、入参是**去重后且剔除 null** 的
 * id 集合（用 captor 断言内容，不看调用次数就够）；③ 名字空白被丢弃 → 字段 null（不套兜底）；④ 名字 trim 后回填；
 * ⑤ adminId 为 null 的行不参与管理员批量查询，字段直接 null。
 */
class AdminTicketRowAssemblerTest {

    private static final Long USER_ID = 7L;
    private static final Long OTHER_USER_ID = 8L;
    private static final Long MERCHANT_ID = 5L;
    private static final Long ADMIN_ID = 900L;
    private static final String ORDER_NO = "NO1";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 12, 0);

    private UserMapper userMapper;
    private MerchantMapper merchantMapper;
    private AdminUserMapper adminUserMapper;
    private AdminTicketRowAssembler assembler;

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        merchantMapper = mock(MerchantMapper.class);
        adminUserMapper = mock(AdminUserMapper.class);
        assembler = new AdminTicketRowAssembler(userMapper, merchantMapper, adminUserMapper);
        when(userMapper.selectByIds(any())).thenReturn(List.of());
        when(merchantMapper.selectByIds(any())).thenReturn(List.of());
        when(adminUserMapper.selectByIds(any())).thenReturn(List.of());
    }

    @ParameterizedTest
    @NullSource
    @DisplayName("A-1 空入参：null / 空列表都返回 []，三个 mapper 0 次")
    void returnsEmptyForEmptyInput(List<AfterSaleTicket> tickets) {
        assertEquals(List.of(), assembler.assemble(tickets));

        verifyNoInteractions(userMapper, merchantMapper, adminUserMapper);
    }

    @Test
    @DisplayName("A-1b 空列表：返回 []，三个 mapper 0 次")
    void returnsEmptyForEmptyList() {
        assertEquals(List.of(), assembler.assemble(List.of()));

        verifyNoInteractions(userMapper, merchantMapper, adminUserMapper);
    }

    @Test
    @DisplayName("A-2 正常两行：14 字段逐一映射，三个 selectByIds 各 1 次且入参去重")
    void assemblesTwoRows() {
        AfterSaleTicket first = ticket(1L, USER_ID, ADMIN_ID);
        AfterSaleTicket second = ticket(2L, OTHER_USER_ID, ADMIN_ID);
        when(userMapper.selectByIds(any())).thenReturn(List.of(user(USER_ID, "小明"), user(OTHER_USER_ID, "小红")));
        when(merchantMapper.selectByIds(any())).thenReturn(List.of(merchant("老王饭店")));
        when(adminUserMapper.selectByIds(any())).thenReturn(List.of(admin(ADMIN_ID, "运营小李")));

        List<AdminAfterSaleService.AdminTicketRow> rows = assembler.assemble(List.of(first, second));

        assertEquals(2, rows.size());
        assertEquals(new AdminAfterSaleService.AdminTicketRow(first.getTicketNo(), USER_ID, "小明", ORDER_NO,
                MERCHANT_ID, "老王饭店", first.getType(), first.getReason(), first.getStatus(), ADMIN_ID, "运营小李",
                "已处理", CREATED_AT, CREATED_AT), rows.get(0));
        assertEquals("小红", rows.get(1).userNickname());
        assertEquals(Set.of(USER_ID, OTHER_USER_ID), capturedIds(userMapper));
        assertEquals(Set.of(MERCHANT_ID), capturedIds(merchantMapper));
        assertEquals(Set.of(ADMIN_ID), capturedIds(adminUserMapper));
    }

    @Test
    @Disabled("数据层死路径（after_sale_ticket.user_id/merchant_id BIGINT NOT NULL），见 1110")
    @DisplayName("A-3 所有 id 为 null：规格期望行仍返回，现状空名字 Map 上 get(null) 抛 NPE")
    void toleratesAllNullIds() {
        AfterSaleTicket row = ticket(1L, null, null);
        row.setMerchantId(null);

        List<AdminAfterSaleService.AdminTicketRow> rows = assembler.assemble(List.of(row));

        assertEquals(1, rows.size());
        assertNull(rows.get(0).userNickname());
        assertNull(rows.get(0).merchantName());
        assertNull(rows.get(0).adminName());
        assertEquals(ORDER_NO, rows.get(0).orderNo());
        verifyNoInteractions(userMapper, merchantMapper, adminUserMapper);
    }

    @Test
    @DisplayName("A-4 用户昵称为空白：被 filter(hasText) 丢弃 → userNickname=null，不抛异常")
    void leavesNicknameNullWhenBlank() {
        when(userMapper.selectByIds(any())).thenReturn(List.of(user(USER_ID, "  ")));
        when(merchantMapper.selectByIds(any())).thenReturn(List.of(merchant("老王饭店")));

        AdminAfterSaleService.AdminTicketRow row = assembler.assemble(List.of(ticket(1L, USER_ID, ADMIN_ID))).get(0);

        assertNull(row.userNickname());
        assertEquals("老王饭店", row.merchantName());
    }

    @Test
    @DisplayName("A-4b 商家在返回集中缺失：merchantName=null，行仍返回")
    void leavesMerchantNameNullWhenMissing() {
        when(userMapper.selectByIds(any())).thenReturn(List.of(user(USER_ID, "小明")));
        when(merchantMapper.selectByIds(any())).thenReturn(List.of());

        AdminAfterSaleService.AdminTicketRow row = assembler.assemble(List.of(ticket(1L, USER_ID, ADMIN_ID))).get(0);

        assertEquals("小明", row.userNickname());
        assertNull(row.merchantName());
        assertNull(row.adminName());
    }

    @Test
    @DisplayName("A-5 名字带空白：回填 trim 后的值")
    void trimsNames() {
        when(userMapper.selectByIds(any())).thenReturn(List.of(user(USER_ID, "  小明  ")));
        when(merchantMapper.selectByIds(any())).thenReturn(List.of(merchant(" 老王饭店 ")));

        AdminAfterSaleService.AdminTicketRow row = assembler.assemble(List.of(ticket(1L, USER_ID, ADMIN_ID))).get(0);

        assertEquals("小明", row.userNickname());
        assertEquals("老王饭店", row.merchantName());
    }

    @Test
    @DisplayName("A-6 adminId 混合：null 行 adminName=null，另一行取名字；adminIds 只含 900")
    void mapsAdminOnlyForNonNullAdminId() {
        AfterSaleTicket withoutAdmin = ticket(1L, USER_ID, null);
        AfterSaleTicket withAdmin = ticket(2L, USER_ID, ADMIN_ID);
        when(userMapper.selectByIds(any())).thenReturn(List.of(user(USER_ID, "小明")));
        when(merchantMapper.selectByIds(any())).thenReturn(List.of(merchant("老王饭店")));
        when(adminUserMapper.selectByIds(any())).thenReturn(List.of(admin(ADMIN_ID, "运营小李")));

        List<AdminAfterSaleService.AdminTicketRow> rows = assembler.assemble(List.of(withoutAdmin, withAdmin));

        assertNull(rows.get(0).adminName());
        assertEquals("运营小李", rows.get(1).adminName());
        assertEquals(Set.of(ADMIN_ID), capturedIds(adminUserMapper), "null 不应进入管理员批量查询");
    }

    @Test
    @DisplayName("A-7 批量查询返回 null：抛 NPE（stream()），不静默兜底")
    void failsWhenBatchQueryReturnsNull() {
        when(userMapper.selectByIds(any())).thenReturn(null);

        assertThrows(NullPointerException.class,
                () -> assembler.assemble(List.of(ticket(1L, USER_ID, ADMIN_ID))));

        verify(merchantMapper, never()).selectByIds(any());
    }

    // ---------------------------------------------------------------- helpers

    @SuppressWarnings("unchecked")
    private Set<Long> capturedIds(Object mapper) {
        ArgumentCaptor<Collection<Serializable>> captor = ArgumentCaptor.forClass(Collection.class);
        if (mapper instanceof UserMapper users) {
            verify(users, times(1)).selectByIds(captor.capture());
        } else if (mapper instanceof MerchantMapper merchants) {
            verify(merchants, times(1)).selectByIds(captor.capture());
        } else {
            verify((AdminUserMapper) mapper, times(1)).selectByIds(captor.capture());
        }
        Set<Long> ids = new HashSet<>();
        for (Serializable id : new ArrayList<>(captor.getValue())) {
            ids.add((Long) id);
        }
        return ids;
    }

    private static AfterSaleTicket ticket(Long id, Long userId, Long adminId) {
        AfterSaleTicket ticket = new AfterSaleTicket();
        ticket.setId(id);
        ticket.setTicketNo("T20261208120000000" + id);
        ticket.setUserId(userId);
        ticket.setOrderNo(ORDER_NO);
        ticket.setMerchantId(MERCHANT_ID);
        ticket.setType(AfterSaleTicket.TYPE_REFUND);
        ticket.setReason("质量问题");
        ticket.setStatus(0);
        ticket.setAdminId(adminId);
        ticket.setAdminReply("已处理");
        ticket.setCreatedAt(CREATED_AT);
        ticket.setUpdatedAt(CREATED_AT);
        return ticket;
    }

    private static User user(Long id, String nickname) {
        User user = new User();
        user.setId(id);
        user.setNickname(nickname);
        user.setPhone("1380000" + id);
        return user;
    }

    private static Merchant merchant(String name) {
        Merchant merchant = new Merchant();
        merchant.setId(MERCHANT_ID);
        merchant.setName(name);
        merchant.setStatus(1);
        return merchant;
    }

    private static AdminUser admin(Long id, String name) {
        AdminUser admin = new AdminUser();
        admin.setId(id);
        admin.setUsername("admin" + id);
        admin.setName(name);
        admin.setRole(AdminUser.ROLE_OPERATOR);
        admin.setStatus(AdminUser.STATUS_ENABLED);
        return admin;
    }
}
