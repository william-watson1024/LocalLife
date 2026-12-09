package com.locallife.merchant.auth;

import com.locallife.auth.MerchantLogin;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.entity.MerchantStaff;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.merchant.mapper.MerchantStaffMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 商户请求二次校验闸门的单元测试：每个请求用库里的行复核「员工在、未禁用、没换店、商户未停用」。
 * <p>
 * 矩阵重点锁：① 校验顺序（token → 员工 → 同店 → 商户），前三步失败都不查商户表；
 * ② 四条失败全是 401，第一条文案是英文 `missing merchant token`；
 * ③ 返回**库里的** staff（role/status 用库值，不信 token）；④ `login.merchantId()` 为 null 时无保护（NPE）。
 */
class MerchantGuardTest {

    private static final Long STAFF_ID = 11L;
    private static final Long MERCHANT_ID = 5L;
    private static final Long OTHER_MERCHANT_ID = 8L;
    private static final String PHONE = "13800001234";

    private MerchantStaffMapper staffMapper;
    private MerchantMapper merchantMapper;
    private MerchantGuard guard;

    @BeforeEach
    void setUp() {
        staffMapper = mock(MerchantStaffMapper.class);
        merchantMapper = mock(MerchantMapper.class);
        guard = new MerchantGuard(staffMapper, merchantMapper);
    }

    @Test
    @DisplayName("G-1 无 token：401 英文「missing merchant token」，两张表 0 次")
    void rejectsMissingToken() {
        assertBizError(ResultCode.UNAUTHORIZED, "missing merchant token", () -> guard.check(null));

        verifyNoInteractions(staffMapper, merchantMapper);
    }

    @Test
    @DisplayName("G-2 员工不存在：401「商户账号不可用，请重新登录」，不查商户")
    void rejectsUnknownStaff() {
        when(staffMapper.selectById(STAFF_ID)).thenReturn(null);

        assertBizError(ResultCode.UNAUTHORIZED, "商户账号不可用，请重新登录",
                () -> guard.check(login(STAFF_ID, MERCHANT_ID)));

        verifyNoInteractions(merchantMapper);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {MerchantStaff.DISABLED})
    @DisplayName("G-3 员工被禁用 / status 为 null：同一 401 文案")
    void rejectsInactiveStaff(Integer staffStatus) {
        when(staffMapper.selectById(STAFF_ID)).thenReturn(staff(staffStatus, MERCHANT_ID));

        assertBizError(ResultCode.UNAUTHORIZED, "商户账号不可用，请重新登录",
                () -> guard.check(login(STAFF_ID, MERCHANT_ID)));

        verifyNoInteractions(merchantMapper);
    }

    @Test
    @DisplayName("G-4 员工换店：401「商户登录信息已失效，请重新登录」，不查商户")
    void rejectsMerchantSwitch() {
        when(staffMapper.selectById(STAFF_ID)).thenReturn(staff(MerchantStaff.ENABLED, OTHER_MERCHANT_ID));

        assertBizError(ResultCode.UNAUTHORIZED, "商户登录信息已失效，请重新登录",
                () -> guard.check(login(STAFF_ID, MERCHANT_ID)));

        verifyNoInteractions(merchantMapper);
    }

    @Test
    @DisplayName("G-5 staffId 为 null：按查不到处理，401 员工不可用，selectById(null) 1 次")
    void rejectsNullStaffId() {
        when(staffMapper.selectById(null)).thenReturn(null);
        MerchantLogin login = new MerchantLogin(null, MERCHANT_ID, PHONE);

        assertBizError(ResultCode.UNAUTHORIZED, "商户账号不可用，请重新登录", () -> guard.check(login));

        verify(staffMapper, times(1)).selectById(null);
    }

    @Test
    @DisplayName("G-6 商户不存在：401「商户已停用」")
    void rejectsMissingMerchant() {
        when(staffMapper.selectById(STAFF_ID)).thenReturn(staff(MerchantStaff.ENABLED, MERCHANT_ID));
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.UNAUTHORIZED, "商户已停用", () -> guard.check(login(STAFF_ID, MERCHANT_ID)));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0})
    @DisplayName("G-7 商户停用 / status 为 null：同一 401「商户已停用」")
    void rejectsInactiveMerchant(Integer merchantStatus) {
        when(staffMapper.selectById(STAFF_ID)).thenReturn(staff(MerchantStaff.ENABLED, MERCHANT_ID));
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(merchantStatus));

        assertBizError(ResultCode.UNAUTHORIZED, "商户已停用", () -> guard.check(login(STAFF_ID, MERCHANT_ID)));
    }

    @Test
    @DisplayName("G-8 正常通过：返回库里的同一 staff 引用，role=2 来自库")
    void returnsStaffFromDatabase() {
        MerchantStaff dbStaff = staff(MerchantStaff.ENABLED, MERCHANT_ID);
        dbStaff.setRole(MerchantStaff.ROLE_STAFF);
        when(staffMapper.selectById(STAFF_ID)).thenReturn(dbStaff);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(1));

        MerchantStaff result = guard.check(login(STAFF_ID, MERCHANT_ID));

        assertSame(dbStaff, result);
        assertEquals(Integer.valueOf(MerchantStaff.ROLE_STAFF), result.getRole());
        verify(staffMapper, times(1)).selectById(STAFF_ID);
        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static MerchantLogin login(Long staffId, Long merchantId) {
        return new MerchantLogin(staffId, merchantId, PHONE);
    }

    private static MerchantStaff staff(Integer status, Long merchantId) {
        MerchantStaff staff = new MerchantStaff();
        staff.setId(STAFF_ID);
        staff.setMerchantId(merchantId);
        staff.setPhone(PHONE);
        staff.setName("店长");
        staff.setRole(MerchantStaff.ROLE_OWNER);
        staff.setStatus(status);
        return staff;
    }

    private static Merchant merchant(Integer status) {
        Merchant merchant = new Merchant();
        merchant.setId(MERCHANT_ID);
        merchant.setName("老王饭店");
        merchant.setStatus(status);
        merchant.setOpenStatus(1);
        return merchant;
    }
}
