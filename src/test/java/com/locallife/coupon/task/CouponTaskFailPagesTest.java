package com.locallife.coupon.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.CursorPageResult;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.coupon.task.mapper.CouponTaskFailMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 失败明细分页样例：首页 COUNT、后续页不再 COUNT、乐观多查一条判断 hasMore。
 * <p>
 * 运营后台和商户端共用这套推进规则，任何一侧改分页都不能只改自己那份。
 */
class CouponTaskFailPagesTest {

    private CouponTaskFailMapper failMapper;

    @BeforeEach
    void setUp() {
        failMapper = mock(CouponTaskFailMapper.class);
    }

    private static CouponTaskFail fail(int rowNo, long id) {
        CouponTaskFail row = new CouponTaskFail();
        row.setRowNo(rowNo);
        row.setId(id);
        return row;
    }

    private static PageQuery pageSize(int size) {
        PageQuery query = new PageQuery();
        query.setSize(String.valueOf(size));
        return query;
    }

    @Test
    void statusFilterAcceptsNullAndKnownValues() {
        assertNull(CouponTaskFailPages.requireStatus(null));
        assertEquals(CouponTaskFail.OPEN, CouponTaskFailPages.requireStatus(CouponTaskFail.OPEN));
        assertEquals(CouponTaskFail.RESOLVED, CouponTaskFailPages.requireStatus(CouponTaskFail.RESOLVED));
    }

    @Test
    void unknownStatusRejected() {
        BizException e = assertThrows(BizException.class, () -> CouponTaskFailPages.requireStatus(2));
        assertEquals(ResultCode.PARAM_ERROR.getCode(), e.getCode());
        assertEquals("失败状态不正确", e.getMessage());
        assertThrows(BizException.class, () -> CouponTaskFailPages.requireStatus(-1));
    }

    @Test
    @DisplayName("首页返回 total；多查的那条不进结果，游标指向第 size 条")
    void firstPageReturnsTotalAndNextCursor() {
        when(failMapper.selectCount(any())).thenReturn(5L);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1, 10), fail(2, 11), fail(3, 12)));

        CursorPageResult<CouponTaskFail> page = CouponTaskFailPages.cursor(
                failMapper, new LambdaQueryWrapper<>(), null, pageSize(2), Function.identity());

        assertEquals(2, page.records().size());
        assertEquals(5L, page.total().longValue());
        assertTrue(page.hasMore());
        assertEquals(2, page.size());
        CouponTaskFailCursor next = CouponTaskFailCursor.decode(page.nextCursor());
        assertEquals(2, next.rowNo());
        assertEquals(11L, next.id());
    }

    @Test
    @DisplayName("最后一页 hasMore=false、没有 nextCursor")
    void lastPageHasNoCursor() {
        when(failMapper.selectCount(any())).thenReturn(2L);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(1, 10), fail(2, 11)));

        CursorPageResult<CouponTaskFail> page = CouponTaskFailPages.cursor(
                failMapper, new LambdaQueryWrapper<>(), null, pageSize(5), Function.identity());

        assertFalse(page.hasMore());
        assertNull(page.nextCursor());
        assertEquals(2L, page.total().longValue());
    }

    @Test
    @DisplayName("带游标的后续页不再 COUNT，total 返回 null")
    void subsequentPageSkipsCount() {
        String cursor = new CouponTaskFailCursor(3, 12).encode();
        when(failMapper.selectList(any())).thenReturn(List.of(fail(4, 13)));

        CursorPageResult<CouponTaskFail> page = CouponTaskFailPages.cursor(
                failMapper, new LambdaQueryWrapper<>(), cursor, pageSize(5), Function.identity());

        assertNull(page.total());
        verify(failMapper, never()).selectCount(any());
        assertEquals(1, page.records().size());
        assertFalse(page.hasMore());
        assertNull(page.nextCursor());
    }

    @Test
    void emptyPageHasNoCursor() {
        when(failMapper.selectCount(any())).thenReturn(0L);
        when(failMapper.selectList(any())).thenReturn(List.of());

        CursorPageResult<CouponTaskFail> page = CouponTaskFailPages.cursor(
                failMapper, new LambdaQueryWrapper<>(), null, pageSize(20), Function.identity());

        assertTrue(page.records().isEmpty());
        assertEquals(0L, page.total().longValue());
        assertFalse(page.hasMore());
        assertNull(page.nextCursor());
    }

    @Test
    @DisplayName("行转换器对每条记录生效，不是只转第一页")
    void rowMapperAppliedToEveryRecord() {
        when(failMapper.selectCount(any())).thenReturn(1L);
        when(failMapper.selectList(any())).thenReturn(List.of(fail(9, 90)));

        CursorPageResult<String> page = CouponTaskFailPages.cursor(
                failMapper, new LambdaQueryWrapper<>(), null, pageSize(10), row -> "row-" + row.getRowNo());

        assertEquals(List.of("row-9"), page.records());
    }
}
