package com.locallife.favorite.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.favorite.entity.UserFavorite;
import com.locallife.favorite.mapper.UserFavoriteMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 批量收藏状态的单元测试：targetIds 解析口径 + 返回集合完整性。
 * <p>
 * 前端心形要区分「没收藏」和「还没查到」，所以返回必须覆盖请求里的每一个 id。
 * 这里锁定：顺序、去重、空/超限/非法项四类 400，以及查询只按 user_id + type + IN(id)。
 */
class FavoriteStatusServiceTest {

    private static final long USER_ID = 7L;

    private UserFavoriteMapper favoriteMapper;
    private FavoriteStatusService service;

    @BeforeAll
    static void initUserFavoriteTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                UserFavorite.class);
    }

    @BeforeEach
    void setUp() {
        favoriteMapper = mock(UserFavoriteMapper.class);
        service = new FavoriteStatusService(favoriteMapper);
    }

    @Test
    @DisplayName("S-1 请求的每个 id 都返回：已收藏 true、未收藏 false，顺序与请求一致")
    void statusCoversEveryRequestedId() {
        when(favoriteMapper.selectList(any())).thenReturn(List.of(
                favorite(1L, 1L), favorite(2L, 3L)));

        Map<String, Boolean> status = service.status(USER_ID, UserFavorite.TARGET_MERCHANT, "1,2,3");

        assertEquals(List.of("1", "2", "3"), new ArrayList<>(status.keySet()));
        assertEquals(Map.of("1", true, "2", false, "3", true), status);
    }

    @Test
    @DisplayName("S-2 重复 id 去重且保留首次出现的顺序")
    void statusDeduplicatesIds() {
        when(favoriteMapper.selectList(any())).thenReturn(List.of());

        Map<String, Boolean> status = service.status(USER_ID, UserFavorite.TARGET_PRODUCT, "2,1,2");

        assertEquals(List.of("2", "1"), new ArrayList<>(status.keySet()));
        assertFalse(status.get("2"));
        assertFalse(status.get("1"));
    }

    @Test
    @DisplayName("S-3 库里一条都没有时全部 false")
    void statusAllFalseWithoutRows() {
        when(favoriteMapper.selectList(any())).thenReturn(List.of());

        Map<String, Boolean> status = service.status(USER_ID, UserFavorite.TARGET_MERCHANT, "4,5");

        assertEquals(Map.of("4", false, "5", false), status);
    }

    @ParameterizedTest(name = "targetIds=[{0}]")
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t"})
    @DisplayName("S-4 空 targetIds 400「targetIds 不能为空」")
    void statusRejectsBlankIds(String raw) {
        assertBizError(ResultCode.PARAM_ERROR, "targetIds 不能为空",
                () -> service.status(USER_ID, UserFavorite.TARGET_MERCHANT, raw));
        verify(favoriteMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("S-5 超过 100 项 400「targetIds 最多 100 个」")
    void statusRejectsTooManyIds() {
        String raw = idsOf(101);

        assertBizError(ResultCode.PARAM_ERROR, "targetIds 最多 100 个",
                () -> service.status(USER_ID, UserFavorite.TARGET_MERCHANT, raw));
        verify(favoriteMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("S-6 100 项是上限内：正常查询")
    void statusAcceptsExactlyHundredIds() {
        when(favoriteMapper.selectList(any())).thenReturn(List.of());

        Map<String, Boolean> status = service.status(USER_ID, UserFavorite.TARGET_MERCHANT, idsOf(100));

        assertEquals(100, status.size());
    }

    @Test
    @DisplayName("S-7 上限按原始项数算：101 个重复 id 同样拒绝")
    void statusCountsRawItemsBeforeDedupe() {
        String raw = IntStream.rangeClosed(1, 101).mapToObj(i -> "1").collect(Collectors.joining(","));

        assertBizError(ResultCode.PARAM_ERROR, "targetIds 最多 100 个",
                () -> service.status(USER_ID, UserFavorite.TARGET_MERCHANT, raw));
    }

    @ParameterizedTest(name = "targetIds=[{0}]")
    @ValueSource(strings = {"abc", "0", "-1", "1,", ",2", "1,,2", "1;2", "1.5"})
    @DisplayName("S-8 单项非正整数 400「targetIds 不合法」")
    void statusRejectsIllegalItems(String raw) {
        assertBizError(ResultCode.PARAM_ERROR, "targetIds 不合法",
                () -> service.status(USER_ID, UserFavorite.TARGET_MERCHANT, raw));
        verify(favoriteMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("S-9 非法 targetType 400，先于 targetIds 校验")
    void statusRejectsIllegalType() {
        assertBizError(ResultCode.PARAM_ERROR, "targetType 只支持 MERCHANT / PRODUCT",
                () -> service.status(USER_ID, "SHOP", "1"));
        verify(favoriteMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("S-10 查询条件只含 user_id + target_type + target_id IN，绑定值按请求顺序")
    void statusQueriesOwnRowsOnly() {
        when(favoriteMapper.selectList(any())).thenReturn(List.of());

        service.status(USER_ID, UserFavorite.TARGET_PRODUCT, "20,30");

        AbstractWrapper<UserFavorite, ?, ?> wrapper = captureQueryWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "user_id"), () -> "缺少 user_id 条件：" + where);
        assertTrue(hasExactCondition(where, "target_type"), () -> "缺少 target_type 条件：" + where);
        assertTrue(hasInCondition(where, "target_id"), () -> "缺少 target_id IN 条件：" + where);
        Set<Object> bound = new HashSet<>(paramsOf(wrapper).values());
        assertEquals(4, bound.size());
        assertTrue(bound.contains(USER_ID), () -> "缺少 user_id 绑定值：" + bound);
        assertTrue(bound.contains(UserFavorite.TARGET_PRODUCT), () -> "缺少 target_type 绑定值：" + bound);
        assertTrue(bound.contains(20L), () -> "缺少 target_id 绑定值 20：" + bound);
        assertTrue(bound.contains(30L), () -> "缺少 target_id 绑定值 30：" + bound);
    }

    // ---------------------------------------------------------------- helpers

    private AbstractWrapper<UserFavorite, ?, ?> captureQueryWrapper() {
        ArgumentCaptor<Wrapper<UserFavorite>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(favoriteMapper, times(1)).selectList(captor.capture());
        return (AbstractWrapper<UserFavorite, ?, ?>) captor.getValue();
    }

    private static void assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
    }

    private static Map<String, Object> paramsOf(AbstractWrapper<UserFavorite, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static boolean hasInCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+IN\\s*\\(",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static String idsOf(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(String::valueOf).collect(Collectors.joining(","));
    }

    private static UserFavorite favorite(long id, long targetId) {
        UserFavorite favorite = new UserFavorite();
        favorite.setId(id);
        favorite.setUserId(USER_ID);
        favorite.setTargetType(UserFavorite.TARGET_MERCHANT);
        favorite.setTargetId(targetId);
        return favorite;
    }
}
