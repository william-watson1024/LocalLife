package com.locallife.merchant.service;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.mapper.MerchantMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 商户门店资料服务的单元测试：读取本店资料、全量更新 10 个可编辑字段、营业状态机切换。
 * <p>
 * 本类此前零覆盖。矩阵重点锁：① 状态机全表（待开业只能 →1，0 不可手动设置，1↔2 与同值都放行）；
 * ② 校验顺序「目标态先于查库、存在性先于转移判定」；③ 字段口径 name/category/address trim、
 * phone/businessHours/tags 空白归一为 `""`，且全量覆盖不会碰到 status/openStatus/rating/坐标/佣金率。
 * 本类只走 `selectById`/`updateById`，不需要注册 MyBatis 表元数据。
 */
class MerchantProfileServiceTest {

    private static final Long MERCHANT_ID = 5L;
    private static final String NAME = "老王饭店";
    private static final String CATEGORY = "美食";
    private static final String ADDRESS = "中山路1号";
    private static final String PHONE = "13800000000";
    private static final String BUSINESS_HOURS = "10:00-22:00";
    private static final String TAGS = "川菜";
    private static final BigDecimal AVG_PRICE = new BigDecimal("80");
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 1, 10, 0);

    private MerchantMapper merchantMapper;
    private MerchantProfileService service;

    @BeforeEach
    void setUp() {
        merchantMapper = mock(MerchantMapper.class);
        service = new MerchantProfileService(merchantMapper);
    }

    // -------------------------------------------------------------------- get

    @ParameterizedTest(name = "openStatus={0}")
    @MethodSource("openStatusCases")
    @DisplayName("G-1 正常读取：待开业/营业中/停业/null 都返回同一实体（不按状态过滤）")
    void getReturnsMerchantRegardlessOfOpenStatus(Integer openStatus) {
        Merchant merchant = merchant(openStatus);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant);

        Merchant result = service.get(MERCHANT_ID);

        assertSame(merchant, result);
        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
    }

    @Test
    @DisplayName("G-2 商家不存在：NOT_FOUND「merchant not found」")
    void getRejectsMissingMerchant() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "merchant not found", () -> service.get(MERCHANT_ID));
    }

    @Test
    @DisplayName("G-3 merchantId 为 null：404 且不查库")
    void getRejectsNullMerchantId() {
        assertBizError(ResultCode.NOT_FOUND, "merchant not found", () -> service.get(null));

        verifyNoInteractions(merchantMapper);
    }

    // ----------------------------------------------------------------- update

    @Test
    @DisplayName("U-1 正常全量更新：patch 只含 10 个可编辑字段 + id，回读返回")
    void updateOverwritesEditableFields() {
        Merchant updated = merchant(0);
        updated.setName("老王饭店");
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(updated);

        Merchant result = service.update(MERCHANT_ID, profileRequest(" 老王饭店 ", " 美食 ", " 中山路1号 ",
                " 13800000000 ", " 10:00-22:00 ", " 川菜 ", AVG_PRICE, 1, 300, 2));

        assertSame(updated, result);
        Merchant patch = capturePatch();
        assertEquals(MERCHANT_ID, patch.getId());
        assertEquals(NAME, patch.getName());
        assertEquals(CATEGORY, patch.getCategory());
        assertEquals(ADDRESS, patch.getAddress());
        assertEquals(PHONE, patch.getPhone());
        assertEquals(BUSINESS_HOURS, patch.getBusinessHours());
        assertEquals(TAGS, patch.getTags());
        assertEquals(AVG_PRICE, patch.getAvgPrice());
        assertEquals(Integer.valueOf(1), patch.getHasPrivateRoom());
        assertEquals(Integer.valueOf(300), patch.getMetroDistanceM());
        assertEquals(Integer.valueOf(2), patch.getSpicyLevel());
        for (String forbidden : List.of("status", "openStatus", "rating", "latitude", "longitude",
                "commissionRate")) {
            assertNull(readField(patch, forbidden), () -> "全量更新不得碰 " + forbidden);
        }
        verify(merchantMapper, times(1)).updateById(any(Merchant.class));
        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
    }

    @Test
    @DisplayName("U-2 名称 trim 后不足 2 字：PARAM_ERROR「店铺名称为 2-64 个字符」，不写库")
    void updateRejectsTooShortName() {
        assertBizError(ResultCode.PARAM_ERROR, "店铺名称为 2-64 个字符",
                () -> service.update(MERCHANT_ID, profileRequest(" 店 ", CATEGORY, ADDRESS, PHONE,
                        BUSINESS_HOURS, TAGS, AVG_PRICE, 1, 300, 2)));

        verifyNoInteractions(merchantMapper);
    }

    @Test
    @DisplayName("U-3 名称恰好 2 字：通过，patch 落 trim 后的值")
    void updateAcceptsTwoCharacterName() {
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0));

        service.update(MERCHANT_ID, profileRequest(" 老王 ", CATEGORY, ADDRESS, PHONE, BUSINESS_HOURS, TAGS,
                AVG_PRICE, 1, 300, 2));

        assertEquals("老王", capturePatch().getName());
    }

    @Test
    @DisplayName("U-4 名称 trim：patch 无首尾空白，其它字段不受影响")
    void updateTrimsName() {
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0));

        service.update(MERCHANT_ID, profileRequest("  老王饭店  ", CATEGORY, ADDRESS, PHONE, BUSINESS_HOURS,
                TAGS, AVG_PRICE, 1, 300, 2));

        Merchant patch = capturePatch();
        assertEquals(NAME, patch.getName());
        assertEquals(CATEGORY, patch.getCategory());
        assertEquals(ADDRESS, patch.getAddress());
    }

    @Test
    @DisplayName("U-5 category/address trim：patch 落 trim 后值")
    void updateTrimsCategoryAndAddress() {
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0));

        service.update(MERCHANT_ID, profileRequest(NAME, " 美食 ", " 中山路1号 ", PHONE, BUSINESS_HOURS, TAGS,
                AVG_PRICE, 1, 300, 2));

        Merchant patch = capturePatch();
        assertEquals(CATEGORY, patch.getCategory());
        assertEquals(ADDRESS, patch.getAddress());
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("blankOptionalTextCases")
    @DisplayName("U-6 可选文本空白/null 归一为 \"\"（不是 null，也不是原空白串）")
    void updateNormalizesBlankOptionalTexts(String phone, String businessHours, String tags) {
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0));

        service.update(MERCHANT_ID, profileRequest(NAME, CATEGORY, ADDRESS, phone, businessHours, tags,
                AVG_PRICE, 1, 300, 2));

        Merchant patch = capturePatch();
        assertEquals("", patch.getPhone());
        assertEquals("", patch.getBusinessHours());
        assertEquals("", patch.getTags());
    }

    @Test
    @DisplayName("U-7 可选文本 trim：有值时落 trim 后值")
    void updateTrimsOptionalTexts() {
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0));

        service.update(MERCHANT_ID, profileRequest(NAME, CATEGORY, ADDRESS, " 13800000000 ",
                " 10:00-22:00 ", " 川菜 ", AVG_PRICE, 1, 300, 2));

        Merchant patch = capturePatch();
        assertEquals(PHONE, patch.getPhone());
        assertEquals(BUSINESS_HOURS, patch.getBusinessHours());
        assertEquals(TAGS, patch.getTags());
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("nullRequiredTextCases")
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("U-8 必填文本为 null：抛 NPE（.trim()），不写库")
    void updateFailsOnNullRequiredText(String name, String category, String address) {
        assertThrows(NullPointerException.class,
                () -> service.update(MERCHANT_ID, profileRequest(name, category, address, PHONE,
                        BUSINESS_HOURS, TAGS, AVG_PRICE, 1, 300, 2)));

        verify(merchantMapper, never()).updateById(any(Merchant.class));
    }

    @Test
    @DisplayName("U-9 服务层不校验数值域：负价格/包间 9/负距离/辣度 9 都原样进 patch")
    void updateSkipsNumericValidation() {
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0));

        service.update(MERCHANT_ID, profileRequest(NAME, CATEGORY, ADDRESS, PHONE, BUSINESS_HOURS, TAGS,
                new BigDecimal("-1"), 9, -1, 9));

        Merchant patch = capturePatch();
        assertEquals(0, patch.getAvgPrice().compareTo(new BigDecimal("-1")));
        assertEquals(Integer.valueOf(9), patch.getHasPrivateRoom());
        assertEquals(Integer.valueOf(-1), patch.getMetroDistanceM());
        assertEquals(Integer.valueOf(9), patch.getSpicyLevel());
    }

    @Test
    @DisplayName("U-10 更新 0 行（商家已删/并发）：404「merchant not found」，不回读")
    void updateRejectsZeroAffectedRows() {
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "merchant not found",
                () -> service.update(MERCHANT_ID, profileRequest(NAME, CATEGORY, ADDRESS, PHONE,
                        BUSINESS_HOURS, TAGS, AVG_PRICE, 1, 300, 2)));

        verify(merchantMapper, never()).selectById(any());
    }

    @Test
    @DisplayName("U-11 更新成功但回读为空：404「merchant not found」，updateById 已 1 次")
    void updateRejectsMissingReadBack() {
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "merchant not found",
                () -> service.update(MERCHANT_ID, profileRequest(NAME, CATEGORY, ADDRESS, PHONE,
                        BUSINESS_HOURS, TAGS, AVG_PRICE, 1, 300, 2)));

        verify(merchantMapper, times(1)).updateById(any(Merchant.class));
    }

    @Test
    @DisplayName("U-12 merchantId 为 null：patch.id=null → 0 行 → 404，不 NPE")
    void updateToleratesNullMerchantId() {
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "merchant not found",
                () -> service.update(null, profileRequest(NAME, CATEGORY, ADDRESS, PHONE, BUSINESS_HOURS, TAGS,
                        AVG_PRICE, 1, 300, 2)));

        assertNull(capturePatch().getId(), "id 为 null 时应原样带上");
    }

    // -------------------------------------------------------- updateOpenStatus

    @Test
    @DisplayName("O-1 首次开业（0→1）：patch 只含 id 与 openStatus=1，回读 2 次")
    void updateOpenStatusPublishesPendingStore() {
        Merchant opened = merchant(MerchantProfileService.OPEN_STATUS_OPEN);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0), opened);
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);

        Merchant result = service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_OPEN);

        assertSame(opened, result);
        Merchant patch = capturePatch();
        assertEquals(MERCHANT_ID, patch.getId());
        assertEquals(Integer.valueOf(1), patch.getOpenStatus());
        assertNull(patch.getName());
        assertNull(patch.getStatus());
        assertNull(patch.getRating());
        verify(merchantMapper, times(2)).selectById(MERCHANT_ID);
    }

    @Test
    @DisplayName("O-2 营业中→停业（1→2）：patch openStatus=2")
    void updateOpenStatusClosesOpenStore() {
        when(merchantMapper.selectById(MERCHANT_ID))
                .thenReturn(merchant(1), merchant(MerchantProfileService.OPEN_STATUS_CLOSED));
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);

        Merchant result = service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_CLOSED);

        assertEquals(Integer.valueOf(2), result.getOpenStatus());
        assertEquals(Integer.valueOf(2), capturePatch().getOpenStatus());
    }

    @Test
    @DisplayName("O-3 停业→重新开业（2→1）：patch openStatus=1")
    void updateOpenStatusReopensClosedStore() {
        when(merchantMapper.selectById(MERCHANT_ID))
                .thenReturn(merchant(2), merchant(MerchantProfileService.OPEN_STATUS_OPEN));
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);

        Merchant result = service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_OPEN);

        assertEquals(Integer.valueOf(1), result.getOpenStatus());
    }

    @Test
    @DisplayName("O-4 待开业直接停业（0→2）：PARAM_ERROR「待开业店铺请先开业」，不写库")
    void updateOpenStatusRejectsPendingToClosed() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0));

        assertBizError(ResultCode.PARAM_ERROR, "待开业店铺请先开业",
                () -> service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_CLOSED));

        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
        verify(merchantMapper, never()).updateById(any(Merchant.class));
    }

    @Test
    @DisplayName("O-5 openStatus 为 null 按待开业：目标 1 可开业，目标 2 报「待开业店铺请先开业」")
    void updateOpenStatusTreatsNullAsPending() {
        Merchant pending = merchant(null);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(pending, merchant(1));
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);

        assertEquals(Integer.valueOf(1),
                service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_OPEN).getOpenStatus());
        verify(merchantMapper, times(1)).updateById(any(Merchant.class));

        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(pending);
        assertBizError(ResultCode.PARAM_ERROR, "待开业店铺请先开业",
                () -> service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_CLOSED));
        verify(merchantMapper, times(1)).updateById(any(Merchant.class));
    }

    @Test
    @DisplayName("O-6 目标设为待开业（0）：PARAM_ERROR「不支持手动设置为待开业」，先于查库")
    void updateOpenStatusRejectsPendingTarget() {
        assertBizError(ResultCode.PARAM_ERROR, "不支持手动设置为待开业",
                () -> service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_PENDING));

        verifyNoInteractions(merchantMapper);
    }

    @ParameterizedTest(name = "openStatus={0}")
    @ValueSource(ints = {3, -1})
    @DisplayName("O-7 目标越界：PARAM_ERROR「营业状态不正确」，不查库")
    void updateOpenStatusRejectsOutOfRangeTarget(int openStatus) {
        assertBizError(ResultCode.PARAM_ERROR, "营业状态不正确",
                () -> service.updateOpenStatus(MERCHANT_ID, openStatus));

        verifyNoInteractions(merchantMapper);
    }

    @Test
    @DisplayName("O-8 商家不存在：404「merchant not found」，不写库")
    void updateOpenStatusRejectsMissingMerchant() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "merchant not found",
                () -> service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_OPEN));

        verify(merchantMapper, never()).updateById(any(Merchant.class));
    }

    @Test
    @DisplayName("O-9 改状态 0 行：404「merchant not found」，第二次回读 0 次")
    void updateOpenStatusRejectsZeroAffectedRows() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(1));
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(0);

        assertBizError(ResultCode.NOT_FOUND, "merchant not found",
                () -> service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_CLOSED));

        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
    }

    @ParameterizedTest(name = "currentOpenStatus={0}")
    @ValueSource(ints = {1, 2})
    @DisplayName("O-10 同值切换（1→1 / 2→2）：不抛异常，正常回读")
    void updateOpenStatusAllowsSameValue(int currentOpenStatus) {
        Merchant unchanged = merchant(currentOpenStatus);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(unchanged, unchanged);
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);

        Merchant result = service.updateOpenStatus(MERCHANT_ID, currentOpenStatus);

        assertEquals(Integer.valueOf(currentOpenStatus), result.getOpenStatus());
        verify(merchantMapper, times(1)).updateById(any(Merchant.class));
    }

    @Test
    @DisplayName("O-11 校验顺序：目标态先于存在性，0/3 都报 400 而不是 404")
    void updateOpenStatusValidatesTargetBeforeLookup() {
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.PARAM_ERROR, "不支持手动设置为待开业",
                () -> service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_PENDING));
        assertBizError(ResultCode.PARAM_ERROR, "营业状态不正确",
                () -> service.updateOpenStatus(MERCHANT_ID, 3));

        verifyNoInteractions(merchantMapper);
    }

    @Test
    @DisplayName("O-12 平台停用的商家仍可改营业状态：服务层不校验 status")
    void updateOpenStatusIgnoresPlatformStatus() {
        Merchant disabled = merchant(1);
        disabled.setStatus(0);
        when(merchantMapper.selectById(MERCHANT_ID))
                .thenReturn(disabled, merchant(MerchantProfileService.OPEN_STATUS_CLOSED));
        when(merchantMapper.updateById(any(Merchant.class))).thenReturn(1);

        Merchant result = service.updateOpenStatus(MERCHANT_ID, MerchantProfileService.OPEN_STATUS_CLOSED);

        assertEquals(Integer.valueOf(2), result.getOpenStatus());
        assertEquals(Integer.valueOf(2), capturePatch().getOpenStatus());
        assertNull(capturePatch().getStatus(), "patch 不应碰平台账号状态");
    }

    // ---------------------------------------------------------------- helpers

    private Merchant capturePatch() {
        ArgumentCaptor<Merchant> patchCaptor = ArgumentCaptor.forClass(Merchant.class);
        verify(merchantMapper, times(1)).updateById(patchCaptor.capture());
        return patchCaptor.getValue();
    }

    private static Object readField(Merchant merchant, String field) {
        return switch (field) {
            case "status" -> merchant.getStatus();
            case "openStatus" -> merchant.getOpenStatus();
            case "rating" -> merchant.getRating();
            case "latitude" -> merchant.getLatitude();
            case "longitude" -> merchant.getLongitude();
            case "commissionRate" -> merchant.getCommissionRate();
            default -> throw new IllegalArgumentException("unknown field: " + field);
        };
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static Merchant merchant(Integer openStatus) {
        Merchant merchant = new Merchant();
        merchant.setId(MERCHANT_ID);
        merchant.setName(NAME);
        merchant.setCategory(CATEGORY);
        merchant.setAddress(ADDRESS);
        merchant.setPhone(PHONE);
        merchant.setBusinessHours(BUSINESS_HOURS);
        merchant.setTags(TAGS);
        merchant.setAvgPrice(AVG_PRICE);
        merchant.setHasPrivateRoom(1);
        merchant.setMetroDistanceM(300);
        merchant.setSpicyLevel(2);
        merchant.setStatus(1);
        merchant.setOpenStatus(openStatus);
        merchant.setRating(new BigDecimal("4.5"));
        merchant.setLatitude(new BigDecimal("31.2304"));
        merchant.setLongitude(new BigDecimal("121.4737"));
        merchant.setCommissionRate(new BigDecimal("0.10"));
        merchant.setCreatedAt(CREATED_AT);
        merchant.setUpdatedAt(CREATED_AT);
        return merchant;
    }

    private static MerchantProfileService.UpdateProfileRequest profileRequest(String name, String category,
                                                                              String address, String phone,
                                                                              String businessHours, String tags,
                                                                              BigDecimal avgPrice,
                                                                              Integer hasPrivateRoom,
                                                                              Integer metroDistanceM,
                                                                              Integer spicyLevel) {
        return new MerchantProfileService.UpdateProfileRequest(name, category, address, phone, businessHours, tags,
                avgPrice, hasPrivateRoom, metroDistanceM, spicyLevel);
    }

    private static Stream<Arguments> openStatusCases() {
        return Stream.of(
                Arguments.of((Integer) null),
                Arguments.of(0),
                Arguments.of(1),
                Arguments.of(2));
    }

    private static Stream<Arguments> blankOptionalTextCases() {
        return Stream.of(
                Arguments.of("", "   ", null),
                Arguments.of(null, null, "  "));
    }

    private static Stream<Arguments> nullRequiredTextCases() {
        return Stream.of(
                Arguments.of(null, CATEGORY, ADDRESS),
                Arguments.of(NAME, null, ADDRESS),
                Arguments.of(NAME, CATEGORY, null));
    }
}
