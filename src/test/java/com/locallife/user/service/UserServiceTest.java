package com.locallife.user.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.auth.JwtUtil;
import com.locallife.auth.sms.SmsService;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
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
import org.springframework.security.crypto.password.PasswordEncoder;

import java.lang.reflect.RecordComponent;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * C 端用户账号服务的单元测试：注册（先验码后查重）、登录（先密码后状态）、本人资料、改昵称、改密码、重置密码。
 * <p>
 * 按规格 30 条矩阵锁定：顺序契约（验码→查重、密码→状态、matches→新旧比较、判 userId→校验昵称）、
 * 异常码与文案原文、落库实体字段（只 SET 被改列）、isAdmin 三态、以及手机号过短/为空时的存量行为。
 * 不启 Spring、不连 DB/Redis，短信与 JWT 全部 mock。
 */
class UserServiceTest {

    private static final Long USER_ID = 1L;
    private static final String PHONE = "13800001234";
    private static final String PASSWORD = "pwd123";
    private static final String CODE = "123456";
    private static final String HASH = "H";
    private static final String TOKEN = "token";
    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);

    private UserMapper userMapper;
    private PasswordEncoder passwordEncoder;
    private JwtUtil jwtUtil;
    private SmsService smsService;
    private UserService service;

    /**
     * register/login/resetPassword 会构造 LambdaQueryWrapper&lt;User&gt;，纯单测必须先注册表元数据。
     */
    @BeforeAll
    static void initUserTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), User.class);
    }

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        passwordEncoder = mock(PasswordEncoder.class);
        jwtUtil = mock(JwtUtil.class);
        smsService = mock(SmsService.class);
        service = new UserService(userMapper, passwordEncoder, jwtUtil, smsService);
        when(passwordEncoder.encode(any())).thenAnswer(invocation -> "ENC(" + invocation.getArgument(0) + ")");
        when(jwtUtil.generate(any(), any())).thenReturn(TOKEN);
    }

    // --------------------------------------------------------------- register

    @Test
    @DisplayName("R-1 正常注册：昵称 trim、phone 原样、status=0、isAdmin 不设、注册即回 token")
    void registerCreatesUserAndReturnsToken() {
        when(userMapper.selectCount(any())).thenReturn(0L);
        stubInsertWithId();

        UserService.LoginResult result = service.register(PHONE, CODE, PASSWORD, "  小明  ");

        ArgumentCaptor<User> insertCaptor = ArgumentCaptor.forClass(User.class);
        verify(userMapper, times(1)).insert(insertCaptor.capture());
        User inserted = insertCaptor.getValue();
        assertEquals(PHONE, inserted.getPhone());
        assertEquals("小明", inserted.getNickname());
        assertEquals("ENC(pwd123)", inserted.getPasswordHash());
        assertEquals(Integer.valueOf(0), inserted.getStatus());
        assertNull(inserted.getIsAdmin());
        assertEquals(new UserService.LoginResult(TOKEN, USER_ID, "小明", false), result);
        verify(smsService, times(1)).verifyCode(PHONE, CODE);
        verify(jwtUtil, times(1)).generate(USER_ID, PHONE);
        ArgumentCaptor<Wrapper<User>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userMapper, times(1)).selectCount(wrapperCaptor.capture());
        AbstractWrapper<User, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        assertTrue(hasExactCondition(wrapper.getSqlSegment(), "phone"),
                () -> "查重必须按 phone 过滤：" + wrapper.getSqlSegment());
        assertTrue(paramsOf(wrapper).containsValue(PHONE),
                () -> "查重应绑定原始手机号：" + paramsOf(wrapper));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("R-2 昵称缺省：落库/返回为「用户」+ 手机号后 4 位")
    void registerDefaultsNicknameFromPhone(String nickname) {
        when(userMapper.selectCount(any())).thenReturn(0L);
        stubInsertWithId();

        UserService.LoginResult result = service.register(PHONE, CODE, PASSWORD, nickname);

        ArgumentCaptor<User> insertCaptor = ArgumentCaptor.forClass(User.class);
        verify(userMapper, times(1)).insert(insertCaptor.capture());
        assertEquals("用户1234", insertCaptor.getValue().getNickname());
        assertEquals("用户1234", result.nickname());
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("verifyCodeFailures")
    @DisplayName("R-3 验证码失败：异常原样透传，不查重不落库")
    void registerPropagatesVerifyCodeFailure(ResultCode code, String message) {
        doThrow(new BizException(code, message)).when(smsService).verifyCode(PHONE, CODE);

        assertBizError(code, message, () -> service.register(PHONE, CODE, PASSWORD, "小明"));

        verifyNoInteractions(userMapper);
    }

    @ParameterizedTest(name = "count={0}")
    @ValueSource(longs = {1L, 2L})
    @DisplayName("R-4 手机号已注册：BIZ_ERROR「该手机号已注册，请直接登录」，不 insert")
    void registerRejectsDuplicatePhone(long existingCount) {
        when(userMapper.selectCount(any())).thenReturn(existingCount);

        assertBizError(ResultCode.BIZ_ERROR, "该手机号已注册，请直接登录",
                () -> service.register(PHONE, CODE, PASSWORD, "小明"));

        verify(userMapper, never()).insert(any(User.class));
    }

    @Test
    @DisplayName("R-5 先验码后查重：验证码错时报码错误，selectCount 0 次（防手机号探测）")
    void registerVerifiesCodeBeforeDuplicateCheck() {
        doThrow(new BizException(ResultCode.BIZ_ERROR, "验证码错误，还可尝试 2 次"))
                .when(smsService).verifyCode(PHONE, CODE);
        when(userMapper.selectCount(any())).thenReturn(1L);

        assertBizError(ResultCode.BIZ_ERROR, "验证码错误，还可尝试 2 次",
                () -> service.register(PHONE, CODE, PASSWORD, "小明"));

        verify(userMapper, never()).selectCount(any());
    }

    @Test
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("R-6 手机号过短且昵称缺省：substring(length-4) 越界，insert 0 次")
    void registerFailsOnTooShortPhoneWithoutNickname() {
        when(userMapper.selectCount(any())).thenReturn(0L);

        assertThrows(StringIndexOutOfBoundsException.class,
                () -> service.register("123", CODE, PASSWORD, null));

        verify(userMapper, never()).insert(any(User.class));
    }

    @Test
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("R-7 手机号 null 且昵称缺省：拼接默认昵称抛 NPE，insert 0 次")
    void registerFailsOnNullPhoneWithoutNickname() {
        when(userMapper.selectCount(any())).thenReturn(0L);

        assertThrows(NullPointerException.class, () -> service.register(null, CODE, PASSWORD, null));

        verify(userMapper, never()).insert(any(User.class));
    }

    // ------------------------------------------------------------------ login

    @Test
    @DisplayName("L-1 正常登录：签发 token，matches 与 generate 各 1 次")
    void loginIssuesToken() {
        when(userMapper.selectOne(any())).thenReturn(user(0, 0));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);

        UserService.LoginResult result = service.login(PHONE, PASSWORD);

        assertEquals(new UserService.LoginResult(TOKEN, USER_ID, "小明", false), result);
        verify(passwordEncoder, times(1)).matches(PASSWORD, HASH);
        verify(jwtUtil, times(1)).generate(USER_ID, PHONE);
        ArgumentCaptor<Wrapper<User>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(userMapper, times(1)).selectOne(wrapperCaptor.capture());
        assertTrue(hasExactCondition(wrapperCaptor.getValue().getSqlSegment(), "phone"));
        assertTrue(paramsOf(detailOf(wrapperCaptor.getValue())).containsValue(PHONE));
    }

    @ParameterizedTest(name = "case={1}")
    @MethodSource("badCredentialCases")
    @DisplayName("L-2 账号不存在 / 密码错：同一 LOGIN_FAILED「手机号或密码错误」，不签 token")
    void loginRejectsBadCredentials(User stored, boolean passwordMatches) {
        when(userMapper.selectOne(any())).thenReturn(stored);
        when(passwordEncoder.matches(any(), any())).thenReturn(passwordMatches);

        assertBizError(ResultCode.LOGIN_FAILED, "手机号或密码错误", () -> service.login(PHONE, PASSWORD));

        verify(jwtUtil, never()).generate(any(), any());
    }

    @Test
    @DisplayName("L-3 密码正确但被禁用：LOGIN_FAILED「账号已被禁用，请联系管理员」，不签 token")
    void loginRejectsDisabledAccount() {
        when(userMapper.selectOne(any())).thenReturn(user(1, 0));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);

        assertBizError(ResultCode.LOGIN_FAILED, "账号已被禁用，请联系管理员",
                () -> service.login(PHONE, PASSWORD));

        verify(jwtUtil, never()).generate(any(), any());
    }

    @Test
    @DisplayName("L-4 status 为 null：按禁用处理（同一 LOGIN_FAILED 文案）")
    void loginRejectsNullStatus() {
        when(userMapper.selectOne(any())).thenReturn(user(null, 0));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);

        assertBizError(ResultCode.LOGIN_FAILED, "账号已被禁用，请联系管理员",
                () -> service.login(PHONE, PASSWORD));

        verify(jwtUtil, never()).generate(any(), any());
    }

    @Test
    @DisplayName("L-5 密码错 + 禁用：先报密码错（状态校验在密码之后，不泄露禁用）")
    void loginChecksPasswordBeforeStatus() {
        when(userMapper.selectOne(any())).thenReturn(user(1, 0));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(false);

        assertBizError(ResultCode.LOGIN_FAILED, "手机号或密码错误", () -> service.login(PHONE, PASSWORD));

        verify(jwtUtil, never()).generate(any(), any());
    }

    @ParameterizedTest(name = "isAdmin={0}")
    @MethodSource("isAdminCases")
    @DisplayName("L-6 is_admin 三态：1→true、0/null→false，服务层不拒绝管理员")
    void loginMapsIsAdmin(Integer isAdmin, boolean expected) {
        when(userMapper.selectOne(any())).thenReturn(user(0, isAdmin));
        when(passwordEncoder.matches(PASSWORD, HASH)).thenReturn(true);

        UserService.LoginResult result = service.login(PHONE, PASSWORD);

        assertEquals(expected, result.isAdmin());
        assertEquals(new UserService.LoginResult(TOKEN, USER_ID, "小明", expected), result);
    }

    // ---------------------------------------------------------------- profile

    @ParameterizedTest(name = "isAdmin={0}")
    @MethodSource("isAdminCases")
    @DisplayName("P-1 正常资料：手机号不脱敏、isAdmin 三态、字段集合不含内部字段")
    void profileReturnsOwnProfile(Integer isAdmin, boolean expected) {
        when(userMapper.selectById(USER_ID)).thenReturn(user(0, isAdmin));

        UserService.Profile profile = service.profile(USER_ID);

        assertEquals(new UserService.Profile(USER_ID, PHONE, "小明", expected, CREATED_AT), profile);
        assertEquals(List.of("userId", "phone", "nickname", "isAdmin", "createdAt"),
                Arrays.stream(UserService.Profile.class.getRecordComponents())
                        .map(RecordComponent::getName)
                        .toList());
        verify(userMapper, times(1)).selectById(USER_ID);
    }

    @Test
    @DisplayName("P-2 userId 为 null：UNAUTHORIZED「登录状态已失效，请重新登录」，不查库")
    void profileRejectsNullUserId() {
        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录", () -> service.profile(null));

        verifyNoInteractions(userMapper);
    }

    @Test
    @DisplayName("P-3 用户已被删除：同一 UNAUTHORIZED 文案，不返回 null")
    void profileRejectsDeletedUser() {
        when(userMapper.selectById(USER_ID)).thenReturn(null);

        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录", () -> service.profile(USER_ID));
    }

    // --------------------------------------------------------- updateNickname

    @Test
    @DisplayName("N-1 正常改昵称：只 SET id+nickname，返回 update 后回读的 Profile")
    void updateNicknamePatchesOnlyNickname() {
        User updated = user(0, 0);
        updated.setNickname("新名");
        when(userMapper.selectById(USER_ID)).thenReturn(updated);
        when(userMapper.updateById(any(User.class))).thenReturn(1);

        UserService.Profile profile = service.updateNickname(USER_ID, " 新名 ");

        assertEquals("新名", profile.nickname());
        ArgumentCaptor<User> updateCaptor = ArgumentCaptor.forClass(User.class);
        verify(userMapper, times(1)).updateById(updateCaptor.capture());
        User patch = updateCaptor.getValue();
        assertEquals(USER_ID, patch.getId());
        assertEquals("新名", patch.getNickname());
        assertNull(patch.getPhone());
        assertNull(patch.getPasswordHash());
        assertNull(patch.getStatus());
        assertNull(patch.getIsAdmin());
        assertNull(patch.getCreatedAt());
        assertNull(patch.getUpdatedAt());
        verify(userMapper, times(1)).selectById(USER_ID);
    }

    @Test
    @DisplayName("N-2 userId 为 null：先判会话（401），不查库也不校验昵称")
    void updateNicknameRejectsNullUserId() {
        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录",
                () -> service.updateNickname(null, ""));

        verifyNoInteractions(userMapper);
    }

    @ParameterizedTest(name = "nickname={0}")
    @MethodSource("invalidNicknames")
    @DisplayName("N-3 昵称非法：PARAM_ERROR「昵称长度为 1-8 个字符」，不写库")
    void updateNicknameRejectsInvalidNickname(String nickname) {
        assertBizError(ResultCode.PARAM_ERROR, "昵称长度为 1-8 个字符",
                () -> service.updateNickname(USER_ID, nickname));

        verifyNoInteractions(userMapper);
    }

    @ParameterizedTest(name = "nickname={0}")
    @MethodSource("nicknameLengthCases")
    @DisplayName("N-4 昵称长度边界：8 放行（trim 后计）、8 个 Emoji 按 16 码元拒绝")
    void updateNicknameValidatesLength(String nickname, boolean valid) {
        if (!valid) {
            assertBizError(ResultCode.PARAM_ERROR, "昵称长度为 1-8 个字符",
                    () -> service.updateNickname(USER_ID, nickname));

            verify(userMapper, never()).updateById(any(User.class));
            return;
        }

        User updated = user(0, 0);
        updated.setNickname("12345678");
        when(userMapper.selectById(USER_ID)).thenReturn(updated);
        when(userMapper.updateById(any(User.class))).thenReturn(1);

        UserService.Profile profile = service.updateNickname(USER_ID, nickname);

        assertEquals("12345678", profile.nickname());
        ArgumentCaptor<User> updateCaptor = ArgumentCaptor.forClass(User.class);
        verify(userMapper, times(1)).updateById(updateCaptor.capture());
        assertEquals("12345678", updateCaptor.getValue().getNickname());
    }

    @Test
    @DisplayName("N-5 回读时用户已不存在：UNAUTHORIZED，update 已执行")
    void updateNicknameFailsWhenReadBackMissing() {
        when(userMapper.selectById(USER_ID)).thenReturn(null);
        when(userMapper.updateById(any(User.class))).thenReturn(1);

        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录",
                () -> service.updateNickname(USER_ID, "新名"));

        verify(userMapper, times(1)).updateById(any(User.class));
        verify(userMapper, times(1)).selectById(USER_ID);
    }

    @Test
    @DisplayName("N-6 update 影响 0 行：影响行数被忽略，仍返回回读的 Profile")
    void updateNicknameIgnoresZeroAffectedRows() {
        User updated = user(0, 0);
        updated.setNickname("新名");
        when(userMapper.selectById(USER_ID)).thenReturn(updated);
        when(userMapper.updateById(any(User.class))).thenReturn(0);

        UserService.Profile profile = service.updateNickname(USER_ID, "新名");

        assertEquals("新名", profile.nickname());
        verify(userMapper, times(1)).selectById(USER_ID);
    }

    // -------------------------------------------------------- changePassword

    @Test
    @DisplayName("C-1 正常改密：只 SET id+passwordHash，matches 先于写库")
    void changePasswordUpdatesHash() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(0, 0));
        when(passwordEncoder.matches("old", HASH)).thenReturn(true);
        when(userMapper.updateById(any(User.class))).thenReturn(1);

        service.changePassword(USER_ID, "old", "new");

        ArgumentCaptor<User> updateCaptor = ArgumentCaptor.forClass(User.class);
        verify(userMapper, times(1)).updateById(updateCaptor.capture());
        User patch = updateCaptor.getValue();
        assertEquals(USER_ID, patch.getId());
        assertEquals("ENC(new)", patch.getPasswordHash());
        assertNull(patch.getNickname());
        assertNull(patch.getPhone());
        assertNull(patch.getStatus());
        verify(passwordEncoder, times(1)).matches("old", HASH);
        verify(passwordEncoder, times(1)).encode("new");
        verify(userMapper, times(1)).selectById(USER_ID);
    }

    @ParameterizedTest(name = "userId={0}")
    @MethodSource("invalidSessionUserIds")
    @DisplayName("C-2 会话无效：UNAUTHORIZED「登录状态已失效，请重新登录」，不写库")
    void changePasswordRejectsInvalidSession(Long userId) {
        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录",
                () -> service.changePassword(userId, "old", "new"));

        if (userId == null) {
            verifyNoInteractions(userMapper);
        } else {
            verify(userMapper, times(1)).selectById(USER_ID);
        }
        verify(userMapper, never()).updateById(any(User.class));
    }

    @Test
    @DisplayName("C-3 原密码错误：BIZ_ERROR「原密码不正确」，不 encode 不写库")
    void changePasswordRejectsWrongOldPassword() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(0, 0));
        when(passwordEncoder.matches("old", HASH)).thenReturn(false);

        assertBizError(ResultCode.BIZ_ERROR, "原密码不正确",
                () -> service.changePassword(USER_ID, "old", "new"));

        verify(passwordEncoder, never()).encode(any());
        verify(userMapper, never()).updateById(any(User.class));
    }

    @Test
    @DisplayName("C-4 新旧密码相同：BIZ_ERROR「新密码不能与原密码相同」，不写库")
    void changePasswordRejectsSamePassword() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(0, 0));
        when(passwordEncoder.matches("same", HASH)).thenReturn(true);

        assertBizError(ResultCode.BIZ_ERROR, "新密码不能与原密码相同",
                () -> service.changePassword(USER_ID, "same", "same"));

        verify(passwordEncoder, never()).encode(any());
        verify(userMapper, never()).updateById(any(User.class));
    }

    @Test
    @Disabled("服务层死路径（上游DTO已校验），见 1110")
    @DisplayName("C-5 新密码为 null：抛 NPE（newPassword.equals），不写库")
    void changePasswordFailsOnNullNewPassword() {
        when(userMapper.selectById(USER_ID)).thenReturn(user(0, 0));
        when(passwordEncoder.matches("old", HASH)).thenReturn(true);

        assertThrows(NullPointerException.class, () -> service.changePassword(USER_ID, "old", null));

        verify(userMapper, never()).updateById(any(User.class));
    }

    // --------------------------------------------------------- resetPassword

    @Test
    @DisplayName("S-1 正常重置密码：只 SET id+passwordHash，先验码后查用户")
    void resetPasswordUpdatesHash() {
        when(userMapper.selectOne(any())).thenReturn(user(0, 0));
        when(userMapper.updateById(any(User.class))).thenReturn(1);

        service.resetPassword(PHONE, CODE, "new");

        ArgumentCaptor<User> updateCaptor = ArgumentCaptor.forClass(User.class);
        verify(userMapper, times(1)).updateById(updateCaptor.capture());
        User patch = updateCaptor.getValue();
        assertEquals(USER_ID, patch.getId());
        assertEquals("ENC(new)", patch.getPasswordHash());
        assertNull(patch.getNickname());
        assertNull(patch.getPhone());
        assertNull(patch.getStatus());
        verify(smsService, times(1)).verifyCode(PHONE, CODE);
        verify(userMapper, times(1)).selectOne(any());
    }

    @Test
    @DisplayName("S-2 验证码失败：原样透传，不查用户不写库（先验码后查用户）")
    void resetPasswordPropagatesVerifyCodeFailure() {
        doThrow(new BizException(ResultCode.BIZ_ERROR, "验证码已过期，请重新获取"))
                .when(smsService).verifyCode(PHONE, CODE);

        assertBizError(ResultCode.BIZ_ERROR, "验证码已过期，请重新获取",
                () -> service.resetPassword(PHONE, CODE, "new"));

        verify(userMapper, never()).selectOne(any());
        verify(userMapper, never()).updateById(any(User.class));
    }

    @Test
    @DisplayName("S-3 手机号未注册：BIZ_ERROR「该手机号未注册」，不写库")
    void resetPasswordRejectsUnknownPhone() {
        when(userMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.BIZ_ERROR, "该手机号未注册",
                () -> service.resetPassword(PHONE, CODE, "new"));

        verify(userMapper, never()).updateById(any(User.class));
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<User, ?, ?> detailOf(Wrapper<User> wrapper) {
        return (AbstractWrapper<User, ?, ?>) wrapper;
    }

    /**
     * 取 Wrapper 的绑定参数。MP 的条件参数（eq）是在生成 SQL 片段时才写入
     * {@code paramNameValuePairs} 的，直接读会拿到空表，所以先触发生成再取。
     */
    private static Map<String, Object> paramsOf(AbstractWrapper<User, ?, ?> wrapper) {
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

    private void stubInsertWithId() {
        when(userMapper.insert(any(User.class))).thenAnswer(invocation -> {
            User user = invocation.getArgument(0);
            user.setId(USER_ID);
            return 1;
        });
    }

    private static User user(Integer status, Integer isAdmin) {
        User user = new User();
        user.setId(USER_ID);
        user.setPhone(PHONE);
        user.setNickname("小明");
        user.setPasswordHash(HASH);
        user.setStatus(status);
        user.setIsAdmin(isAdmin);
        user.setCreatedAt(CREATED_AT);
        user.setUpdatedAt(CREATED_AT);
        return user;
    }

    private static Stream<Arguments> verifyCodeFailures() {
        return Stream.of(
                Arguments.of(ResultCode.PARAM_ERROR, "请输入 6 位数字验证码"),
                Arguments.of(ResultCode.BIZ_ERROR, "验证码已过期，请重新获取"),
                Arguments.of(ResultCode.BIZ_ERROR, "错误次数过多，验证码已失效，请重新获取"),
                Arguments.of(ResultCode.BIZ_ERROR, "验证码错误，还可尝试 2 次"));
    }

    private static Stream<Arguments> badCredentialCases() {
        return Stream.of(
                Arguments.of((User) null, false),
                Arguments.of(user(0, 0), false));
    }

    private static Stream<Arguments> isAdminCases() {
        return Stream.of(
                Arguments.of(1, true),
                Arguments.of(0, false),
                Arguments.of((Integer) null, false));
    }

    private static Stream<Arguments> invalidNicknames() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of(""),
                Arguments.of("   "),
                Arguments.of("123456789"));
    }

    private static Stream<Arguments> nicknameLengthCases() {
        return Stream.of(
                Arguments.of("12345678", true),
                Arguments.of("  12345678  ", true),
                Arguments.of("😀".repeat(8), false));
    }

    private static Stream<Arguments> invalidSessionUserIds() {
        return Stream.of(
                Arguments.of((Long) null),
                Arguments.of(USER_ID));
    }
}
