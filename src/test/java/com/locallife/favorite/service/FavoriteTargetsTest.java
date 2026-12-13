package com.locallife.favorite.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.favorite.entity.UserFavorite;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 收藏目标参数口径的单元测试。
 * <p>
 * 写接口、列表过滤、批量状态三处共用 {@link FavoriteTargets}，这里锁定唯一口径：
 * type 只接受 MERCHANT / PRODUCT（前后空白可容忍），id 必须是正整数。
 */
class FavoriteTargetsTest {

    @Test
    @DisplayName("T-1 合法类型原样返回")
    void requireTypeAcceptsBothTypes() {
        assertEquals(UserFavorite.TARGET_MERCHANT, FavoriteTargets.requireType("MERCHANT"));
        assertEquals(UserFavorite.TARGET_PRODUCT, FavoriteTargets.requireType("PRODUCT"));
    }

    @Test
    @DisplayName("T-2 类型前后空白 trim 后返回规范值")
    void requireTypeTrimsWhitespace() {
        assertEquals(UserFavorite.TARGET_MERCHANT, FavoriteTargets.requireType(" MERCHANT "));
        assertEquals(UserFavorite.TARGET_PRODUCT, FavoriteTargets.requireType("\tPRODUCT\n"));
    }

    @ParameterizedTest(name = "targetType=[{0}]")
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t", "\n"})
    @DisplayName("T-3 空类型 400「targetType 不能为空」")
    void requireTypeRejectsBlank(String raw) {
        assertBizError(ResultCode.PARAM_ERROR, "targetType 不能为空",
                () -> FavoriteTargets.requireType(raw));
    }

    @ParameterizedTest(name = "targetType=[{0}]")
    @ValueSource(strings = {"merchant", "SHOP", "PRODUCTS", "商家", "MERCHANT,PRODUCT"})
    @DisplayName("T-4 未知类型 400「targetType 只支持 MERCHANT / PRODUCT」")
    void requireTypeRejectsUnknown(String raw) {
        assertBizError(ResultCode.PARAM_ERROR, "targetType 只支持 MERCHANT / PRODUCT",
                () -> FavoriteTargets.requireType(raw));
    }

    @Test
    @DisplayName("T-5 正整数 id 通过（含 Long.MAX_VALUE）")
    void requireIdAcceptsPositive() {
        assertDoesNotThrow(() -> FavoriteTargets.requireId(1L));
        assertDoesNotThrow(() -> FavoriteTargets.requireId(Long.MAX_VALUE));
    }

    @Test
    @DisplayName("T-6 null id 400「targetId 不合法」")
    void requireIdRejectsNull() {
        assertBizError(ResultCode.PARAM_ERROR, "targetId 不合法",
                () -> FavoriteTargets.requireId(null));
    }

    @ParameterizedTest(name = "targetId={0}")
    @ValueSource(longs = {0L, -1L, -100L})
    @DisplayName("T-7 非正 id 400「targetId 不合法」")
    void requireIdRejectsNonPositive(long targetId) {
        assertBizError(ResultCode.PARAM_ERROR, "targetId 不合法",
                () -> FavoriteTargets.requireId(targetId));
    }

    private static void assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
    }
}
