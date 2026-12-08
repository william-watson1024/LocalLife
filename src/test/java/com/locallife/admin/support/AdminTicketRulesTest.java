package com.locallife.admin.support;

import com.locallife.aftersale.entity.AfterSaleTicket;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 管理端工单入参样例：列表、详情、处理三条入口共用同一套口径。
 * <p>
 * 同一个字段在三个接口上给出不同报错，运营会以为是两个系统；这里锁住归一化与边界。
 */
class AdminTicketRulesTest {

    @Test
    void ticketNoIsTrimmed() {
        assertEquals("T20261208001", AdminTicketRules.requireTicketNo("  T20261208001  "));
    }

    @ParameterizedTest(name = "空白工单号被拒：{0}")
    @ValueSource(strings = {"", "   "})
    void blankTicketNoRejected(String raw) {
        BizException e = assertThrows(BizException.class, () -> AdminTicketRules.requireTicketNo(raw));
        assertEquals(ResultCode.PARAM_ERROR.getCode(), e.getCode());
        assertEquals("缺少工单号", e.getMessage());
    }

    @Test
    void nullTicketNoRejected() {
        assertThrows(BizException.class, () -> AdminTicketRules.requireTicketNo(null));
    }

    @Test
    @DisplayName("工单号最长 32 位，和 ticket_no VARCHAR(32) 对齐")
    void ticketNoLengthBoundary() {
        String max = "T".repeat(AfterSaleTicket.MAX_NO_LENGTH);
        assertEquals(max, AdminTicketRules.requireTicketNo(max));
        assertThrows(BizException.class, () -> AdminTicketRules.requireTicketNo(max + "X"));
    }

    @ParameterizedTest(name = "合法状态 {0}")
    @ValueSource(ints = {0, 1, 2, 3})
    void knownStatusAccepted(int status) {
        AdminTicketRules.requireStatus(status);
    }

    @ParameterizedTest(name = "未知状态 {0} 被拒")
    @ValueSource(ints = {-1, 4})
    void unknownStatusRejected(int status) {
        BizException e = assertThrows(BizException.class, () -> AdminTicketRules.requireStatus(status));
        assertEquals("工单状态不正确", e.getMessage());
    }

    @Test
    void nullStatusMeansNoFilter() {
        AdminTicketRules.requireStatus(null);
    }

    @Test
    void replyIsTrimmed() {
        assertEquals("已处理", AdminTicketRules.normalizeReply("  已处理  "));
    }

    @Test
    @DisplayName("空白回复表示清空，落库为 null；null 表示这次不改")
    void blankReplyBecomesNull() {
        assertNull(AdminTicketRules.normalizeReply("   "));
        assertNull(AdminTicketRules.normalizeReply(""));
        assertNull(AdminTicketRules.normalizeReply(null));
    }

    @Test
    void replyLengthBoundary() {
        String max = "回".repeat(AfterSaleTicket.MAX_REPLY_LENGTH);
        assertEquals(max, AdminTicketRules.normalizeReply(max));
        BizException e = assertThrows(BizException.class,
                () -> AdminTicketRules.normalizeReply(max + "复"));
        assertTrue(e.getMessage().contains(String.valueOf(AfterSaleTicket.MAX_REPLY_LENGTH)));
    }

    @Test
    @DisplayName("关键词空值不带过滤条件，去空白后限 64 字")
    void keywordNormalization() {
        assertNull(AdminTicketRules.plainKeyword(null));
        assertNull(AdminTicketRules.plainKeyword("   "));
        assertEquals("火锅", AdminTicketRules.plainKeyword("  火锅  "));

        String max = "k".repeat(64);
        assertEquals(max, AdminTicketRules.plainKeyword(max));
        BizException e = assertThrows(BizException.class, () -> AdminTicketRules.plainKeyword(max + "k"));
        assertEquals("搜索关键词过长", e.getMessage());
    }
}
