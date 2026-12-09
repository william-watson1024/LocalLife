package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.auth.JwtUtil;
import com.locallife.auth.sms.SmsService;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.entity.MerchantStaff;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.merchant.mapper.MerchantStaffMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 商户登录与自助注册服务的单元测试：登录「密码 → 员工状态 → 商户状态 → 签 token」、本人改密、
 * 注册「先验码 → 查重 → 建店 → 建店长 → 签 token」。
 * <p>
 * 按规格 27 条矩阵锁定：顺序契约（密码错的人看不到「已被禁用」）、两种禁用（员工 1001 / 商户 1000）
 * 各自的错误码、注册默认值（status=1/openStatus=0/rating=0/店长固定字段）、唯一键兜底与 trim 口径，
 * 以及 register 的事务注解边界。不启 Spring、不连 DB/Redis。
 */
class MerchantAuthServiceTest {

    private static final String PHONE = "13800001234";
    private static final String PASSWORD = "pwd123";
    private static final String CODE = "123456";
    private static final String HASH = "H";
    private static final String MTOKEN = "mtoken";
    private static final String MERCHANT_NAME = "老王饭店";
    private static final long STAFF_ID = 11L;
    private static final long MERCHANT_ID = 5L;

    private MerchantStaffMapper staffMapper;
    private MerchantMapper merchantMapper;
    private PasswordEncoder passwordEncoder;
    private JwtUtil jwtUtil;
    private SmsService smsService;
    private MerchantAuthService service;

    /**
     * login/register 会构造 LambdaQueryWrapper&lt;MerchantStaff&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initMerchantStaffTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                MerchantStaff.class);
    }

    @BeforeEach
    void setUp() {
        staffMapper = mock(MerchantStaffMapper.class);
        merchantMapper = mock(MerchantMapper.class);
        passwordEncoder = mock(PasswordEncoder.class);
        jwtUtil = mock(JwtUtil.class);
        smsService = mock(SmsService.class);
        service = new MerchantAuthService(staffMapper, merchantMapper, passwordEncoder, jwtUtil, smsService);
        when(passwordEncoder.encode(any())).thenAnswer(invocation -> "ENC(" + invocation.getArgument(0) + ")");
        when(jwtUtil.generateMerchant(any(), any(), any())).thenReturn(MTOKEN);
    }

    // ----------------------------------------------------------------- login

    @Test
    @DisplayName("L-1 店长正常登录：按 phone 查员工，密码通过后签商户 token")
    void loginIssuesMerchantToken() {
        when(staffMapper.selectOne(any())).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(1, 1));

        MerchantAuthService.LoginResult result = service.login(PHONE, PASSWORD);

        assertEquals(new MerchantAuthService.LoginResult(MTOKEN, STAFF_ID, MERCHANT_ID, MERCHANT_NAME, "店长",
                MerchantStaff.ROLE_OWNER), result);
        ArgumentCaptor<Wrapper<MerchantStaff>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(staffMapper, times(1)).selectOne(wrapperCaptor.capture());
        AbstractWrapper<MerchantStaff, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        assertTrue(hasExactCondition(wrapper.getSqlSegment(), "phone"),
                () -> "登录必须按 phone 查员工：" + wrapper.getSqlSegment());
        assertTrue(paramsOf(wrapper).containsValue(PHONE), () -> "phone 应绑定原始手机号：" + paramsOf(wrapper));
        verify(merchantMapper, times(1)).selectById(MERCHANT_ID);
        verify(jwtUtil, times(1)).generateMerchant(STAFF_ID, MERCHANT_ID, PHONE);
    }

    @Test
    @DisplayName("L-2 账号不存在：LOGIN_FAILED「手机号或密码错误」，不查商户不签 token")
    void loginRejectsUnknownPhone() {
        when(staffMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.LOGIN_FAILED, "手机号或密码错误", () -> service.login(PHONE, PASSWORD));

        verify(merchantMapper, never()).selectById(any());
        verify(jwtUtil, never()).generateMerchant(any(), any(), any());
    }

    @Test
    @DisplayName("L-3 密码错误：同一 LOGIN_FAILED 文案，不查商户不签 token")
    void loginRejectsWrongPassword() {
        when(staffMapper.selectOne(any())).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(false);

        assertBizError(ResultCode.LOGIN_FAILED, "手机号或密码错误", () -> service.login(PHONE, PASSWORD));

        verify(merchantMapper, never()).selectById(any());
        verify(jwtUtil, never()).generateMerchant(any(), any(), any());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {MerchantStaff.DISABLED})
    @DisplayName("L-4 员工被禁用（status=1/null）：LOGIN_FAILED「账号已被禁用」，不查商户")
    void loginRejectsDisabledStaff(Integer status) {
        when(staffMapper.selectOne(any())).thenReturn(staff(status, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);

        assertBizError(ResultCode.LOGIN_FAILED, "账号已被禁用", () -> service.login(PHONE, PASSWORD));

        verify(merchantMapper, never()).selectById(any());
        verify(jwtUtil, never()).generateMerchant(any(), any(), any());
    }

    @Test
    @DisplayName("L-5 商户不存在：BIZ_ERROR（1000）「商户已停用」，不签 token")
    void loginRejectsMissingMerchant() {
        when(staffMapper.selectOne(any())).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(null);

        assertBizError(ResultCode.BIZ_ERROR, "商户已停用", () -> service.login(PHONE, PASSWORD));

        verify(jwtUtil, never()).generateMerchant(any(), any(), any());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0})
    @DisplayName("L-6 商户被停用（status=0/null）：BIZ_ERROR（1000）「商户已停用」")
    void loginRejectsInactiveMerchant(Integer merchantStatus) {
        when(staffMapper.selectOne(any())).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(merchantStatus, 1));

        assertBizError(ResultCode.BIZ_ERROR, "商户已停用", () -> service.login(PHONE, PASSWORD));

        verify(jwtUtil, never()).generateMerchant(any(), any(), any());
    }

    @Test
    @DisplayName("L-7 校验顺序锁定：密码错 + 员工禁用 + 商户停用，只报「手机号或密码错误」")
    void loginChecksPasswordBeforeAnyStatus() {
        when(staffMapper.selectOne(any()))
                .thenReturn(staff(MerchantStaff.DISABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(false);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(0, 0));

        assertBizError(ResultCode.LOGIN_FAILED, "手机号或密码错误", () -> service.login(PHONE, PASSWORD));

        verify(merchantMapper, never()).selectById(any());
        verify(jwtUtil, never()).generateMerchant(any(), any(), any());
    }

    @ParameterizedTest(name = "openStatus={0}")
    @ValueSource(ints = {0, 2})
    @DisplayName("L-8 开业状态不参与登录：openStatus=0 待开业 / 2 停业都能登录")
    void loginIgnoresOpenStatus(int openStatus) {
        when(staffMapper.selectOne(any())).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(1, openStatus));

        MerchantAuthService.LoginResult result = service.login(PHONE, PASSWORD);

        assertEquals(MTOKEN, result.token());
        verify(jwtUtil, times(1)).generateMerchant(STAFF_ID, MERCHANT_ID, PHONE);
    }

    @Test
    @DisplayName("L-9 店员登录：name/role/merchantName 都取自库，不写死常量")
    void loginReturnsStaffFieldsFromDatabase() {
        when(staffMapper.selectOne(any()))
                .thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_STAFF, "收银员"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(merchant(1, 1));

        MerchantAuthService.LoginResult result = service.login(PHONE, PASSWORD);

        assertEquals(new MerchantAuthService.LoginResult(MTOKEN, STAFF_ID, MERCHANT_ID, MERCHANT_NAME, "收银员",
                MerchantStaff.ROLE_STAFF), result);
        assertEquals(Integer.valueOf(MerchantStaff.ROLE_STAFF), result.role());
        assertEquals("收银员", result.name());
        assertEquals(MERCHANT_NAME, result.merchantName());
    }

    @Test
    @DisplayName("L-10 入驻待审核（auditStatus=0）：BIZ_ERROR「入驻申请审核中，请耐心等待」，不签 token")
    void loginRejectsPendingAudit() {
        when(staffMapper.selectOne(any())).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(auditedMerchant(Merchant.AUDIT_PENDING, null));

        assertBizError(ResultCode.BIZ_ERROR, "入驻申请审核中，请耐心等待", () -> service.login(PHONE, PASSWORD));

        verifyNoInteractions(jwtUtil);
    }

    @Test
    @DisplayName("L-11 入驻已驳回且有备注：文案为「入驻申请已被驳回：」+ 备注")
    void loginRejectsRejectedAuditWithRemark() {
        when(staffMapper.selectOne(any())).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);
        when(merchantMapper.selectById(MERCHANT_ID))
                .thenReturn(auditedMerchant(Merchant.AUDIT_REJECTED, "资料不全"));

        assertBizError(ResultCode.BIZ_ERROR, "入驻申请已被驳回：资料不全", () -> service.login(PHONE, PASSWORD));

        verifyNoInteractions(jwtUtil);
    }

    @Test
    @DisplayName("L-12 入驻已驳回但备注为空白：文案不带冒号（判空按 trim）")
    void loginRejectsRejectedAuditWithoutRemark() {
        when(staffMapper.selectOne(any())).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);
        when(merchantMapper.selectById(MERCHANT_ID)).thenReturn(auditedMerchant(Merchant.AUDIT_REJECTED, "  "));

        assertBizError(ResultCode.BIZ_ERROR, "入驻申请已被驳回", () -> service.login(PHONE, PASSWORD));

        verifyNoInteractions(jwtUtil);
    }

    // ---------------------------------------------------------- changePassword

    @Test
    @DisplayName("C-1 正常改密：updateById 只带 id+passwordHash，matches 1 次")
    void changePasswordUpdatesOnlyHash() {
        when(staffMapper.selectById(STAFF_ID)).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches("old", HASH)).thenReturn(true);
        when(staffMapper.updateById(any(MerchantStaff.class))).thenReturn(1);

        service.changePassword(STAFF_ID, "old", "new");

        ArgumentCaptor<MerchantStaff> updateCaptor = ArgumentCaptor.forClass(MerchantStaff.class);
        verify(staffMapper, times(1)).updateById(updateCaptor.capture());
        MerchantStaff patch = updateCaptor.getValue();
        assertEquals(STAFF_ID, patch.getId());
        assertEquals("ENC(new)", patch.getPasswordHash());
        assertNull(patch.getMerchantId());
        assertNull(patch.getPhone());
        assertNull(patch.getName());
        assertNull(patch.getRole());
        assertNull(patch.getStatus());
        verify(passwordEncoder, times(1)).matches("old", HASH);
        verify(staffMapper, times(1)).selectById(STAFF_ID);
    }

    @Test
    @DisplayName("C-2 staffId 为 null：UNAUTHORIZED「登录状态已失效，请重新登录」，不查库")
    void changePasswordRejectsNullStaffId() {
        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录",
                () -> service.changePassword(null, "old", "new"));

        verifyNoInteractions(staffMapper);
    }

    @Test
    @DisplayName("C-3 员工行不存在：同一 UNAUTHORIZED 文案，不写库")
    void changePasswordRejectsMissingStaff() {
        when(staffMapper.selectById(STAFF_ID)).thenReturn(null);

        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录",
                () -> service.changePassword(STAFF_ID, "old", "new"));

        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("C-4 原密码错误：BIZ_ERROR（1000）「原密码不正确」，不 encode 不写库")
    void changePasswordRejectsWrongOldPassword() {
        when(staffMapper.selectById(STAFF_ID)).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches("old", HASH)).thenReturn(false);

        assertBizError(ResultCode.BIZ_ERROR, "原密码不正确",
                () -> service.changePassword(STAFF_ID, "old", "new"));

        verify(passwordEncoder, never()).encode(any());
        verify(staffMapper, never()).updateById(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("C-5 新旧密码相同：本类不做同值校验，照样改密（与 C 端 UserService 不同）")
    void changePasswordAllowsSamePassword() {
        when(staffMapper.selectById(STAFF_ID)).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches("same", HASH)).thenReturn(true);
        when(staffMapper.updateById(any(MerchantStaff.class))).thenReturn(1);

        service.changePassword(STAFF_ID, "same", "same");

        ArgumentCaptor<MerchantStaff> updateCaptor = ArgumentCaptor.forClass(MerchantStaff.class);
        verify(staffMapper, times(1)).updateById(updateCaptor.capture());
        assertEquals("ENC(same)", updateCaptor.getValue().getPasswordHash());
        verify(passwordEncoder, times(1)).encode("same");
    }

    @Test
    @DisplayName("C-6 服务层不校验密码长度：newPassword=\"1\" 照常落库")
    void changePasswordSkipsLengthValidation() {
        when(staffMapper.selectById(STAFF_ID)).thenReturn(staff(MerchantStaff.ENABLED, MerchantStaff.ROLE_OWNER, "店长"));
        when(passwordEncoder.matches("old", HASH)).thenReturn(true);
        when(staffMapper.updateById(any(MerchantStaff.class))).thenReturn(1);

        service.changePassword(STAFF_ID, "old", "1");

        ArgumentCaptor<MerchantStaff> updateCaptor = ArgumentCaptor.forClass(MerchantStaff.class);
        verify(staffMapper, times(1)).updateById(updateCaptor.capture());
        assertEquals("ENC(1)", updateCaptor.getValue().getPasswordHash());
        verify(passwordEncoder, times(1)).encode("1");
    }

    // -------------------------------------------------------------- register

    @Test
    @DisplayName("R-1 正常注册：建店 → 建店长 → 返回待审核（不签 token），文本 trim 后落库")
    void registerCreatesMerchantAndOwner() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        stubMerchantInsert(MERCHANT_ID);
        stubStaffInsert(STAFF_ID);

        MerchantAuthService.RegisterResult result = service.register(
                command(PHONE, CODE, PASSWORD, " 老王饭店 ", " 美食 ", " 中山路1号 "));

        assertEquals(new MerchantAuthService.RegisterResult(MERCHANT_ID, MERCHANT_NAME,
                Merchant.AUDIT_PENDING), result);
        verify(smsService, times(1)).verifyCode(PHONE, CODE);
        verify(merchantMapper, times(1)).insert(any(Merchant.class));
        verify(staffMapper, times(1)).insert(any(MerchantStaff.class));
        // 入驻待审核：注册不再签发 token，登录要等审核通过
        verifyNoInteractions(jwtUtil);
        ArgumentCaptor<Wrapper<MerchantStaff>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(staffMapper, times(1)).selectCount(wrapperCaptor.capture());
        assertTrue(hasExactCondition(wrapperCaptor.getValue().getSqlSegment(), "phone"),
                () -> "查重必须按 phone 过滤：" + wrapperCaptor.getValue().getSqlSegment());
    }

    @Test
    @DisplayName("R-1b 建店即待审核：插入实体的 auditStatus=AUDIT_PENDING，备注与时间留空")
    void registerPersistsPendingAuditStatus() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        stubMerchantInsert(MERCHANT_ID);
        stubStaffInsert(STAFF_ID);

        service.register(command(PHONE, CODE, PASSWORD, MERCHANT_NAME, "美食", "中山路1号"));

        ArgumentCaptor<Merchant> merchantCaptor = ArgumentCaptor.forClass(Merchant.class);
        verify(merchantMapper, times(1)).insert(merchantCaptor.capture());
        Merchant merchant = merchantCaptor.getValue();
        assertEquals(Integer.valueOf(Merchant.AUDIT_PENDING), merchant.getAuditStatus());
        assertEquals(0, merchant.getAuditStatus().intValue());
        assertNull(merchant.getAuditRemark());
        assertNull(merchant.getAuditAt());
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("verifyCodeFailures")
    @DisplayName("R-2 验证码失败：异常原样透传，不查重、不建店、不建店长")
    void registerPropagatesVerifyCodeFailure(ResultCode code, String message) {
        doThrow(new BizException(code, message)).when(smsService).verifyCode(PHONE, CODE);

        assertBizError(code, message,
                () -> service.register(command(PHONE, CODE, PASSWORD, MERCHANT_NAME, "美食", "中山路1号")));

        verifyNoInteractions(staffMapper, merchantMapper, jwtUtil);
    }

    @ParameterizedTest(name = "count={0}")
    @ValueSource(longs = {1L, 2L})
    @DisplayName("R-3 手机号已注册：BIZ_ERROR「该手机号已注册商家账号，请直接登录」，两次 insert 0 次")
    void registerRejectsDuplicatePhone(long existingCount) {
        when(staffMapper.selectCount(any())).thenReturn(existingCount);

        assertBizError(ResultCode.BIZ_ERROR, "该手机号已注册商家账号，请直接登录",
                () -> service.register(command(PHONE, CODE, PASSWORD, MERCHANT_NAME, "美食", "中山路1号")));

        verify(merchantMapper, never()).insert(any(Merchant.class));
        verify(staffMapper, never()).insert(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("R-4 先验码后查重：验证码错时报码错误，selectCount 0 次（防手机号探测）")
    void registerVerifiesCodeBeforeDuplicateCheck() {
        doThrow(new BizException(ResultCode.BIZ_ERROR, "验证码错误，还可尝试 2 次"))
                .when(smsService).verifyCode(PHONE, CODE);
        when(staffMapper.selectCount(any())).thenReturn(1L);

        assertBizError(ResultCode.BIZ_ERROR, "验证码错误，还可尝试 2 次",
                () -> service.register(command(PHONE, CODE, PASSWORD, MERCHANT_NAME, "美食", "中山路1号")));

        verify(staffMapper, never()).selectCount(any());
    }

    @Test
    @DisplayName("R-5 唯一键兜底：staff insert 撞 DuplicateKeyException 转同一句「已注册」，不签 token")
    void registerTranslatesDuplicateKey() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        stubMerchantInsert(MERCHANT_ID);
        when(staffMapper.insert(any(MerchantStaff.class))).thenThrow(new DuplicateKeyException("uk_phone"));

        assertBizError(ResultCode.BIZ_ERROR, "该手机号已注册商家账号，请直接登录",
                () -> service.register(command(PHONE, CODE, PASSWORD, MERCHANT_NAME, "美食", "中山路1号")));

        verify(merchantMapper, times(1)).insert(any(Merchant.class));
        verify(staffMapper, times(1)).insert(any(MerchantStaff.class));
        verify(jwtUtil, never()).generateMerchant(any(), any(), any());
    }

    @Test
    @DisplayName("R-6 建店插入失败：原样抛该异常（不转「已注册」），不建店长")
    void registerPropagatesMerchantInsertFailure() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        IllegalStateException failure = new IllegalStateException("db");
        when(merchantMapper.insert(any(Merchant.class))).thenThrow(failure);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> service.register(command(PHONE, CODE, PASSWORD, MERCHANT_NAME, "美食", "中山路1号")));

        assertSame(failure, thrown);
        verify(staffMapper, never()).insert(any(MerchantStaff.class));
        verify(jwtUtil, never()).generateMerchant(any(), any(), any());
    }

    @Test
    @DisplayName("R-7 建店字段默认值：status=1、openStatus=0、rating=0、空串与 0 补齐、坐标/佣金留 null")
    void registerFillsMerchantDefaults() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        stubMerchantInsert(MERCHANT_ID);
        stubStaffInsert(STAFF_ID);

        service.register(command(PHONE, CODE, PASSWORD, MERCHANT_NAME, "美食", "中山路1号"));

        ArgumentCaptor<Merchant> merchantCaptor = ArgumentCaptor.forClass(Merchant.class);
        verify(merchantMapper, times(1)).insert(merchantCaptor.capture());
        Merchant merchant = merchantCaptor.getValue();
        assertEquals(MERCHANT_NAME, merchant.getName());
        assertEquals("美食", merchant.getCategory());
        assertEquals("中山路1号", merchant.getAddress());
        assertEquals(PHONE, merchant.getPhone());
        assertEquals("", merchant.getBusinessHours());
        assertEquals("", merchant.getTags());
        assertEquals(BigDecimal.ZERO, merchant.getAvgPrice());
        assertEquals(BigDecimal.ZERO, merchant.getRating());
        assertEquals(Integer.valueOf(0), merchant.getHasPrivateRoom());
        assertEquals(Integer.valueOf(0), merchant.getMetroDistanceM());
        assertEquals(Integer.valueOf(0), merchant.getSpicyLevel());
        assertEquals(Integer.valueOf(1), merchant.getStatus());
        assertEquals(Integer.valueOf(0), merchant.getOpenStatus());
        assertNull(merchant.getLatitude());
        assertNull(merchant.getLongitude());
        assertNull(merchant.getCommissionRate());
    }

    @Test
    @DisplayName("R-8 trim 口径：店名/品类/地址 trim，phone 保留首尾空白（商家与店长一致）")
    void registerTrimsTextsButNotPhone() {
        String paddedPhone = " " + PHONE + " ";
        when(staffMapper.selectCount(any())).thenReturn(0L);
        stubMerchantInsert(MERCHANT_ID);
        stubStaffInsert(STAFF_ID);

        service.register(command(paddedPhone, CODE, PASSWORD, " 店 ", " 类 ", " 址 "));

        ArgumentCaptor<Merchant> merchantCaptor = ArgumentCaptor.forClass(Merchant.class);
        ArgumentCaptor<MerchantStaff> staffCaptor = ArgumentCaptor.forClass(MerchantStaff.class);
        verify(merchantMapper, times(1)).insert(merchantCaptor.capture());
        verify(staffMapper, times(1)).insert(staffCaptor.capture());
        assertEquals("店", merchantCaptor.getValue().getName());
        assertEquals("类", merchantCaptor.getValue().getCategory());
        assertEquals("址", merchantCaptor.getValue().getAddress());
        assertEquals(paddedPhone, merchantCaptor.getValue().getPhone());
        assertEquals(paddedPhone, staffCaptor.getValue().getPhone());
        verify(smsService, times(1)).verifyCode(paddedPhone, CODE);
    }

    @Test
    @DisplayName("R-9 店长固定字段：name=\"店长\"、role=1、status=0、merchantId=建店 id")
    void registerFillsOwnerDefaults() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        stubMerchantInsert(MERCHANT_ID);
        stubStaffInsert(STAFF_ID);

        service.register(command(PHONE, CODE, PASSWORD, MERCHANT_NAME, "美食", "中山路1号"));

        ArgumentCaptor<MerchantStaff> staffCaptor = ArgumentCaptor.forClass(MerchantStaff.class);
        verify(staffMapper, times(1)).insert(staffCaptor.capture());
        MerchantStaff owner = staffCaptor.getValue();
        assertEquals(MERCHANT_ID, owner.getMerchantId());
        assertEquals("店长", owner.getName());
        assertEquals(Integer.valueOf(MerchantStaff.ROLE_OWNER), owner.getRole());
        assertEquals(Integer.valueOf(MerchantStaff.ENABLED), owner.getStatus());
        assertEquals("ENC(pwd123)", owner.getPasswordHash());
        assertEquals(PHONE, owner.getPhone());
    }

    @Test
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("R-10 storeName 为 null：trim 抛 NPE，不建店（DTO @NotBlank 才拦）")
    void registerFailsOnNullStoreName() {
        when(staffMapper.selectCount(any())).thenReturn(0L);

        assertThrows(NullPointerException.class,
                () -> service.register(command(PHONE, CODE, PASSWORD, null, "美食", "中山路1号")));

        verify(merchantMapper, never()).insert(any(Merchant.class));
        verify(staffMapper, never()).insert(any(MerchantStaff.class));
    }

    @Test
    @DisplayName("R-11 建店未回填 id：staff.merchantId 与返回值 merchantId 均为 null，审核状态仍为待审核")
    void registerToleratesMerchantWithoutBackfilledId() {
        when(staffMapper.selectCount(any())).thenReturn(0L);
        when(merchantMapper.insert(any(Merchant.class))).thenReturn(1);
        stubStaffInsert(STAFF_ID);

        MerchantAuthService.RegisterResult result = service.register(
                command(PHONE, CODE, PASSWORD, MERCHANT_NAME, "美食", "中山路1号"));

        ArgumentCaptor<MerchantStaff> staffCaptor = ArgumentCaptor.forClass(MerchantStaff.class);
        verify(staffMapper, times(1)).insert(staffCaptor.capture());
        assertNull(staffCaptor.getValue().getMerchantId(), "建店 id 未回填时店长挂不上商户");
        assertNull(result.merchantId());
        assertEquals(Merchant.AUDIT_PENDING, result.auditStatus());
    }

    @Test
    @DisplayName("R-12 事务注解边界：只有 register 带 @Transactional")
    void registerIsTheOnlyTransactionalMethod() throws NoSuchMethodException {
        assertTrue(MerchantAuthService.class
                .getMethod("register", MerchantAuthService.RegisterCommand.class)
                .isAnnotationPresent(Transactional.class), "register 必须带 @Transactional");
        assertFalse(MerchantAuthService.class
                .getMethod("login", String.class, String.class)
                .isAnnotationPresent(Transactional.class), "login 不应带事务");
        assertFalse(MerchantAuthService.class
                .getMethod("changePassword", Long.class, String.class, String.class)
                .isAnnotationPresent(Transactional.class), "changePassword 不应带事务");
        assertFalse(MerchantAuthService.class.isAnnotationPresent(Transactional.class), "事务只在 register 上");
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<MerchantStaff, ?, ?> detailOf(Wrapper<MerchantStaff> wrapper) {
        return (AbstractWrapper<MerchantStaff, ?, ?>) wrapper;
    }

    /**
     * 取 Wrapper 的绑定参数。MP 的条件参数（eq）是在生成 SQL 片段时才写入
     * {@code paramNameValuePairs} 的，直接读会拿到空表，所以先触发生成再取。
     */
    private static Map<String, Object> paramsOf(AbstractWrapper<MerchantStaff, ?, ?> wrapper) {
        wrapper.getSqlSegment();
        return wrapper.getParamNameValuePairs();
    }

    /**
     * 精确匹配「某列 = 占位符」，负向后顾避免被其它列名子串误命中。
     */
    private static boolean hasExactCondition(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*=",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private void stubMerchantInsert(long id) {
        when(merchantMapper.insert(any(Merchant.class))).thenAnswer(invocation -> {
            Merchant merchant = invocation.getArgument(0);
            merchant.setId(id);
            return 1;
        });
    }

    private void stubStaffInsert(long id) {
        when(staffMapper.insert(any(MerchantStaff.class))).thenAnswer(invocation -> {
            MerchantStaff staff = invocation.getArgument(0);
            staff.setId(id);
            return 1;
        });
    }

    private static MerchantAuthService.RegisterCommand command(String phone, String code, String password,
                                                               String storeName, String category, String address) {
        return new MerchantAuthService.RegisterCommand(phone, code, password, storeName, category, address);
    }

    private static MerchantStaff staff(Integer status, int role, String name) {
        MerchantStaff staff = new MerchantStaff();
        staff.setId(STAFF_ID);
        staff.setMerchantId(MERCHANT_ID);
        staff.setPhone(PHONE);
        staff.setName(name);
        staff.setRole(role);
        staff.setPasswordHash(HASH);
        staff.setStatus(status);
        return staff;
    }

    private static Merchant merchant(Integer status, Integer openStatus) {
        Merchant merchant = new Merchant();
        merchant.setId(MERCHANT_ID);
        merchant.setName(MERCHANT_NAME);
        merchant.setStatus(status);
        merchant.setOpenStatus(openStatus);
        return merchant;
    }

    private static Merchant auditedMerchant(Integer auditStatus, String auditRemark) {
        Merchant merchant = merchant(1, 1);
        merchant.setAuditStatus(auditStatus);
        merchant.setAuditRemark(auditRemark);
        return merchant;
    }

    private static Stream<Arguments> verifyCodeFailures() {
        return Stream.of(
                Arguments.of(ResultCode.PARAM_ERROR, "请输入 6 位数字验证码"),
                Arguments.of(ResultCode.BIZ_ERROR, "验证码已过期，请重新获取"),
                Arguments.of(ResultCode.BIZ_ERROR, "错误次数过多，验证码已失效，请重新获取"),
                Arguments.of(ResultCode.BIZ_ERROR, "验证码错误，还可尝试 2 次"));
    }
}
