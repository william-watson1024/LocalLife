package com.locallife.review.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.review.entity.Review;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 评价参数校验（纯静态工具）的单元测试：订单号/评分/内容的服务层兜底口径。
 * <p>
 * 类本身是 `final` + 私有构造器 + 全静态，测试只能同包直接调用。矩阵重点锁：
 * ① 三处文案逐字（含常量拼接的数字）；② 订单号返回 trim 后值、长度上限 32；
 * ③ 空白内容归一为 **null**（不落空串）；④ 内容上限 500（按 trim 后长度判断）。
 */
class ReviewValidationTest {

    private static final String ORDER_NO = "NO123";

    @Test
    @DisplayName("V-1 订单号正常：返回 trim 后的值")
    void normalizesOrderNo() {
        assertEquals(ORDER_NO, ReviewValidation.requireOrderNo("  " + ORDER_NO + "  "));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("V-2 订单号缺失（null/空串/全空白）：400「缺少订单号」")
    void rejectsBlankOrderNo(String raw) {
        assertBizError(ResultCode.PARAM_ERROR, "缺少订单号", () -> ReviewValidation.requireOrderNo(raw));
    }

    @Test
    @DisplayName("V-3 订单号边界：32 字符放行、33 字符 → 400「订单号不正确」")
    void enforcesOrderNoMaxLength() {
        String thirtyTwo = "N".repeat(32);

        assertEquals(thirtyTwo, ReviewValidation.requireOrderNo(thirtyTwo));
        assertBizError(ResultCode.PARAM_ERROR, "订单号不正确",
                () -> ReviewValidation.requireOrderNo("N".repeat(33)));
    }

    @Test
    @DisplayName("V-4 评分边界：1 星与 5 星均放行并返回拆箱值")
    void acceptsRatingBoundaries() {
        assertEquals(Review.MIN_RATING, ReviewValidation.requireRating(Review.MIN_RATING));
        assertEquals(Review.MAX_RATING, ReviewValidation.requireRating(Review.MAX_RATING));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, 6, -1})
    @DisplayName("V-5 评分非法（null/0/6/-1）：400「评分需在 1-5 星之间」")
    void rejectsInvalidRating(Integer rating) {
        assertBizError(ResultCode.PARAM_ERROR, "评分需在 1-5 星之间",
                () -> ReviewValidation.requireRating(rating));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    @DisplayName("V-6 内容空白：返回 null（不落空串、不抛异常）")
    void normalizesBlankContentToNull(String content) {
        assertNull(ReviewValidation.normalizeContent(content));
    }

    @Test
    @DisplayName("V-7 内容长度与 trim：500 放行、501 → 400「评价内容最多 500 字」、两侧空白被 trim")
    void enforcesContentLengthAndTrims() {
        String fiveHundred = "评".repeat(Review.MAX_CONTENT_LENGTH);

        assertEquals(fiveHundred, ReviewValidation.normalizeContent(fiveHundred));
        assertBizError(ResultCode.PARAM_ERROR, "评价内容最多 500 字",
                () -> ReviewValidation.normalizeContent("评".repeat(Review.MAX_CONTENT_LENGTH + 1)));
        assertEquals("评价", ReviewValidation.normalizeContent("  评价  "));
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }
}
