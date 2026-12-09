package com.locallife.favorite.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.favorite.entity.UserFavorite;
import com.locallife.favorite.mapper.UserFavoriteMapper;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.product.entity.Product;
import com.locallife.product.mapper.ProductMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 收藏写入口的单元测试：存在性校验、幂等写入、取消收藏只删自己那一行。
 * <p>
 * 收藏是「我的」数据：add 必须先校验目标存在（商家/套餐），remove 不校验存在性、只按
 * user_id + type + id 删除。这里锁定 404/400 的码与文案、insertIgnore 的落库字段、
 * 以及 delete 的 WHERE 绑定值。
 */
class FavoriteServiceTest {

    private static final long USER_ID = 7L;
    private static final long MERCHANT_ID = 10L;
    private static final long PRODUCT_ID = 20L;

    private UserFavoriteMapper favoriteMapper;
    private MerchantMapper merchantMapper;
    private ProductMapper productMapper;
    private FavoriteService service;

    /**
     * remove 用 lambda 构造 delete wrapper，纯单测必须先注册 UserFavorite 表元数据。
     */
    @BeforeAll
    static void initUserFavoriteTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                UserFavorite.class);
    }

    @BeforeEach
    void setUp() {
        favoriteMapper = mock(UserFavoriteMapper.class);
        merchantMapper = mock(MerchantMapper.class);
        productMapper = mock(ProductMapper.class);
        service = new FavoriteService(favoriteMapper, merchantMapper, productMapper);
    }

    @Test
    @DisplayName("A-1 收藏商家：校验主键存在后 insertIgnore，created_at 交给数据库默认值")
    void addMerchantInsertsFavorite() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(MERCHANT_ID, "蜀九香"));

        service.add(USER_ID, UserFavorite.TARGET_MERCHANT, MERCHANT_ID);

        UserFavorite saved = captureInserted();
        assertEquals(Long.valueOf(USER_ID), saved.getUserId());
        assertEquals(UserFavorite.TARGET_MERCHANT, saved.getTargetType());
        assertEquals(Long.valueOf(MERCHANT_ID), saved.getTargetId());
        assertNull(saved.getCreatedAt());
        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
        verify(productMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("A-2 收藏套餐：只查 product 表，不误查商家")
    void addProductInsertsFavorite() {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(product(PRODUCT_ID, MERCHANT_ID));

        service.add(USER_ID, UserFavorite.TARGET_PRODUCT, PRODUCT_ID);

        UserFavorite saved = captureInserted();
        assertEquals(UserFavorite.TARGET_PRODUCT, saved.getTargetType());
        assertEquals(Long.valueOf(PRODUCT_ID), saved.getTargetId());
        verify(productMapper, times(1)).selectById(PRODUCT_ID);
        verify(merchantMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("A-3 商家不存在：404「商家不存在」，不落库")
    void addMerchantFailsWhenMissing() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "商家不存在",
                () -> service.add(USER_ID, UserFavorite.TARGET_MERCHANT, MERCHANT_ID));
        verify(favoriteMapper, never()).insertIgnore(any());
    }

    @Test
    @DisplayName("A-4 套餐不存在：404「套餐不存在」，不落库")
    void addProductFailsWhenMissing() {
        when(productMapper.selectById(PRODUCT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "套餐不存在",
                () -> service.add(USER_ID, UserFavorite.TARGET_PRODUCT, PRODUCT_ID));
        verify(favoriteMapper, never()).insertIgnore(any());
    }

    @Test
    @DisplayName("A-5 非法类型：400，且不碰任何 mapper")
    void addRejectsIllegalType() {
        assertBizError(ResultCode.PARAM_ERROR, "targetType 只支持 MERCHANT / PRODUCT",
                () -> service.add(USER_ID, "SHOP", MERCHANT_ID));
        verifyNoInteractions(favoriteMapper, merchantMapper, productMapper);
    }

    @ParameterizedTest(name = "targetId={0}")
    @NullSource
    @ValueSource(longs = {0L, -1L})
    @DisplayName("A-6 非法 id：400，且不碰任何 mapper")
    void addRejectsIllegalId(Long targetId) {
        assertBizError(ResultCode.PARAM_ERROR, "targetId 不合法",
                () -> service.add(USER_ID, UserFavorite.TARGET_MERCHANT, targetId));
        verifyNoInteractions(favoriteMapper, merchantMapper, productMapper);
    }

    @Test
    @DisplayName("A-7 重复收藏命中唯一键（insertIgnore 返回 0）：幂等成功，不抛异常")
    void addIsIdempotentOnDuplicate() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(MERCHANT_ID, "蜀九香"));
        when(favoriteMapper.insertIgnore(any())).thenReturn(0);

        assertDoesNotThrow(() -> service.add(USER_ID, UserFavorite.TARGET_MERCHANT, MERCHANT_ID));
        verify(favoriteMapper, times(1)).insertIgnore(any());
    }

    @Test
    @DisplayName("R-1 取消收藏：按 user_id + target_type + target_id 删除，不校验目标存在")
    void removeDeletesOwnRowOnly() {
        service.remove(USER_ID, UserFavorite.TARGET_PRODUCT, PRODUCT_ID);

        AbstractWrapper<UserFavorite, ?, ?> wrapper = captureDeletedWrapper();
        String where = wrapper.getSqlSegment();
        assertTrue(hasExactCondition(where, "user_id"), () -> "缺少 user_id 条件：" + where);
        assertTrue(hasExactCondition(where, "target_type"), () -> "缺少 target_type 条件：" + where);
        assertTrue(hasExactCondition(where, "target_id"), () -> "缺少 target_id 条件：" + where);
        Set<Object> bound = new HashSet<>(paramsOf(wrapper).values());
        assertEquals(3, bound.size());
        assertTrue(bound.contains(USER_ID), () -> "缺少 user_id 绑定值：" + bound);
        assertTrue(bound.contains(UserFavorite.TARGET_PRODUCT), () -> "缺少 target_type 绑定值：" + bound);
        assertTrue(bound.contains(PRODUCT_ID), () -> "缺少 target_id 绑定值：" + bound);
        verifyNoInteractions(merchantMapper, productMapper);
    }

    @Test
    @DisplayName("R-2 取消收藏时类型前后空白被 trim 后落库")
    void removeTrimsType() {
        service.remove(USER_ID, " MERCHANT ", MERCHANT_ID);

        AbstractWrapper<UserFavorite, ?, ?> wrapper = captureDeletedWrapper();
        Set<Object> bound = new HashSet<>(paramsOf(wrapper).values());
        assertEquals(3, bound.size());
        assertTrue(bound.contains(USER_ID), () -> "缺少 user_id 绑定值：" + bound);
        assertTrue(bound.contains(UserFavorite.TARGET_MERCHANT), () -> "缺少 target_type 绑定值：" + bound);
        assertTrue(bound.contains(MERCHANT_ID), () -> "缺少 target_id 绑定值：" + bound);
    }

    @Test
    @DisplayName("R-3 取消收藏非法类型：400，不执行删除")
    void removeRejectsIllegalType() {
        assertBizError(ResultCode.PARAM_ERROR, "targetType 只支持 MERCHANT / PRODUCT",
                () -> service.remove(USER_ID, "SHOP", MERCHANT_ID));
        verify(favoriteMapper, never()).delete(any());
    }

    @ParameterizedTest(name = "targetId={0}")
    @NullSource
    @ValueSource(longs = {0L, -1L})
    @DisplayName("R-4 取消收藏非法 id：400，不执行删除")
    void removeRejectsIllegalId(Long targetId) {
        assertBizError(ResultCode.PARAM_ERROR, "targetId 不合法",
                () -> service.remove(USER_ID, UserFavorite.TARGET_PRODUCT, targetId));
        verify(favoriteMapper, never()).delete(any());
    }

    // ---------------------------------------------------------------- helpers

    private UserFavorite captureInserted() {
        ArgumentCaptor<UserFavorite> captor = ArgumentCaptor.forClass(UserFavorite.class);
        verify(favoriteMapper, times(1)).insertIgnore(captor.capture());
        return captor.getValue();
    }

    private AbstractWrapper<UserFavorite, ?, ?> captureDeletedWrapper() {
        ArgumentCaptor<Wrapper<UserFavorite>> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(favoriteMapper, times(1)).delete(captor.capture());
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

    private static Merchant merchant(long id, String name) {
        Merchant merchant = new Merchant();
        merchant.setId(id);
        merchant.setName(name);
        merchant.setCategory("火锅");
        merchant.setRating(new BigDecimal("4.8"));
        merchant.setAddress("国贸");
        merchant.setOpenStatus(1);
        return merchant;
    }

    private static Product product(long id, long merchantId) {
        Product product = new Product();
        product.setId(id);
        product.setMerchantId(merchantId);
        product.setTitle("双人套餐");
        product.setSalePrice(new BigDecimal("128.00"));
        product.setStatus(1);
        return product;
    }
}
