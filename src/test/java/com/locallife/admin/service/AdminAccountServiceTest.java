package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.auth.JwtUtil;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 管理端账号服务的单元测试：登录成败口径、密码只落 hash、分页投影与更新策略的职责边界。
 * <p>
 * 账号是所有管理端接口的入口：登录必须区分“账号/密码错误”和“账号被禁用”，返回值不能夹带
 * passwordHash；改密/重置必须走 PasswordEncoder 且只 patch 密码字段；update 又把“改自己”和
 * “最后一个超管”的拒绝权交给 policy。这里按 30 个规格测试点锁定异常码/文案、实体字段与协作交互。
 */
class AdminAccountServiceTest {

    private static final LocalDateTime CREATED_AT = LocalDateTime.of(2026, 12, 8, 10, 0);

    private AdminUserMapper adminUserMapper;
    private PasswordEncoder passwordEncoder;
    private JwtUtil jwtUtil;
    private AdminAccountUpdatePolicy updatePolicy;
    private AdminAccountService service;

    /**
     * 纯单元测试不启动 Spring，MyBatis-Plus 解析 lambda 列名前必须先注册 AdminUser 表元数据。
     */
    @BeforeAll
    static void initAdminUserTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), AdminUser.class);
    }

    @BeforeEach
    void setUp() {
        adminUserMapper = mock(AdminUserMapper.class);
        passwordEncoder = mock(PasswordEncoder.class);
        jwtUtil = mock(JwtUtil.class);
        updatePolicy = mock(AdminAccountUpdatePolicy.class);
        service = new AdminAccountService(adminUserMapper, passwordEncoder, jwtUtil, updatePolicy);
    }

    // ------------------------------------------------------------------ login

    @Test
    @DisplayName("LG-1 登录成功：用户名 trim 后查询，返回 DB 字段与 token，verify 密码校验")
    void loginReturnsTokenAndDatabaseFields() {
        AdminUser admin = admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED);
        when(adminUserMapper.selectOne(any())).thenReturn(admin);
        when(passwordEncoder.matches("pwd", "hash")).thenReturn(true);
        when(jwtUtil.generateAdmin(1L, "admin")).thenReturn("token");

        AdminAccountService.LoginResult result = service.login(" admin ", "pwd");

        assertEquals(new AdminAccountService.LoginResult("token", 1L, "admin", "管理员", 1), result);
        ArgumentCaptor<Wrapper<AdminUser>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(adminUserMapper, times(1)).selectOne(wrapperCaptor.capture());
        AbstractWrapper<AdminUser, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(wrapper.getSqlSegment().contains("username"));
        assertTrue(params.containsValue("admin"), "查询条件必须是 trim 后的用户名");
        assertFalse(params.containsValue(" admin "));
        assertEquals(1, params.size(), "登录查询只按用户名过滤，不能附加状态条件");
        verify(passwordEncoder, times(1)).matches("pwd", "hash");
        verify(jwtUtil, times(1)).generateAdmin(1L, "admin");
    }

    @Test
    @DisplayName("LG-2 账号不存在：LOGIN_FAILED「账号或密码错误」，不校验密码不发 token")
    void loginRejectsUnknownAccountWithoutPasswordCheck() {
        when(adminUserMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.LOGIN_FAILED, "账号或密码错误", () -> service.login("admin", "pwd"));

        verifyNoInteractions(passwordEncoder, jwtUtil);
    }

    @Test
    @DisplayName("LG-3 密码错误：与账号不存在同一错误码/文案，不发 token")
    void loginRejectsWrongPassword() {
        when(adminUserMapper.selectOne(any())).thenReturn(
                admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED));
        when(passwordEncoder.matches("bad", "hash")).thenReturn(false);

        assertBizError(ResultCode.LOGIN_FAILED, "账号或密码错误", () -> service.login("admin", "bad"));

        verifyNoInteractions(jwtUtil);
    }

    @Test
    @DisplayName("LG-3b 禁用账号 + 错误密码：仍报「账号或密码错误」，不提前泄露禁用状态")
    void loginDisabledAccountWithWrongPasswordKeepsCredentialError() {
        when(adminUserMapper.selectOne(any())).thenReturn(
                admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_DISABLED));
        when(passwordEncoder.matches("bad", "hash")).thenReturn(false);

        assertBizError(ResultCode.LOGIN_FAILED, "账号或密码错误", () -> service.login("admin", "bad"));

        verifyNoInteractions(jwtUtil);
    }

    @Test
    @DisplayName("LG-4 正确密码 + 已禁用：LOGIN_FAILED「账号已被禁用，请联系超级管理员」，不发 token")
    void loginRejectsDisabledAccount() {
        when(adminUserMapper.selectOne(any())).thenReturn(
                admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_DISABLED));
        when(passwordEncoder.matches("pwd", "hash")).thenReturn(true);

        assertBizError(ResultCode.LOGIN_FAILED, "账号已被禁用，请联系超级管理员", () -> service.login("admin", "pwd"));

        verifyNoInteractions(jwtUtil);
    }

    @Test
    @DisplayName("LG-5 正确密码 + status=null：按禁用处理，不泄露为成功")
    void loginTreatsNullStatusAsDisabled() {
        when(adminUserMapper.selectOne(any())).thenReturn(
                admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, null));
        when(passwordEncoder.matches("pwd", "hash")).thenReturn(true);

        assertBizError(ResultCode.LOGIN_FAILED, "账号已被禁用，请联系超级管理员", () -> service.login("admin", "pwd"));

        verifyNoInteractions(jwtUtil);
    }

    @Test
    @DisplayName("LG-6 username 为 null：trim 成空串查询，未命中即 LOGIN_FAILED")
    void loginWithNullUsernameQueriesEmptyString() {
        when(adminUserMapper.selectOne(any())).thenReturn(null);

        assertBizError(ResultCode.LOGIN_FAILED, "账号或密码错误", () -> service.login(null, "pwd"));

        ArgumentCaptor<Wrapper<AdminUser>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(adminUserMapper, times(1)).selectOne(wrapperCaptor.capture());
        AbstractWrapper<AdminUser, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        wrapper.getSqlSegment();
        assertEquals(1, wrapper.getParamNameValuePairs().size());
        assertTrue(wrapper.getParamNameValuePairs().containsValue(""));
        verifyNoInteractions(passwordEncoder, jwtUtil);
    }

    @Test
    @DisplayName("LG-7 password 为 null/空白：直接 LOGIN_FAILED，不查库不调 encoder")
    void loginRejectsBlankPassword() {
        assertBizError(ResultCode.LOGIN_FAILED, "账号或密码错误", () -> service.login("admin", null));
        assertBizError(ResultCode.LOGIN_FAILED, "账号或密码错误", () -> service.login("admin", "   "));

        verifyNoInteractions(adminUserMapper, passwordEncoder, jwtUtil);
    }

    // ---------------------------------------------------------------- profile

    @Test
    @DisplayName("PR-1 正常资料：AdminProfile 六个字段与实体一致，且不含 passwordHash")
    void profileReturnsFieldsWithoutPasswordHash() {
        AdminUser admin = admin(1L, "admin", "管理员", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED);
        when(adminUserMapper.selectById(1L)).thenReturn(admin);

        AdminAccountService.AdminProfile profile = service.profile(1L);

        assertEquals(new AdminAccountService.AdminProfile(
                1L, "admin", "管理员", 2, 0, CREATED_AT), profile);
        verify(adminUserMapper, times(1)).selectById(1L);
    }

    @Test
    @DisplayName("PR-2 adminId 为 null：UNAUTHORIZED「登录状态已失效，请重新登录」，不查库")
    void profileRejectsNullAdminId() {
        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录", () -> service.profile(null));

        verifyNoInteractions(adminUserMapper);
    }

    @Test
    @DisplayName("PR-3 账号不存在/已禁用/status 为 null：UNAUTHORIZED 同一文案，不返回资料")
    void profileRejectsMissingOrDisabledAccount() {
        AdminUser disabled = admin(1L, "admin", "管理员", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_DISABLED);
        AdminUser nullStatus = admin(1L, "admin", "管理员", AdminUser.ROLE_OPERATOR, null);
        when(adminUserMapper.selectById(1L)).thenReturn(null, disabled, nullStatus);

        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录", () -> service.profile(1L));
        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录", () -> service.profile(1L));
        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录", () -> service.profile(1L));

        verify(adminUserMapper, times(3)).selectById(1L);
    }

    // --------------------------------------------------------- changePassword

    @Test
    @DisplayName("CP-1 正常改密：encode 明文后只 patch id + passwordHash")
    void changePasswordHashesNewPassword() {
        AdminUser admin = admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED);
        when(adminUserMapper.selectById(1L)).thenReturn(admin);
        when(passwordEncoder.matches("old", "hash")).thenReturn(true);
        when(passwordEncoder.encode("newpass1")).thenReturn("newHash");
        when(adminUserMapper.updateById(any(AdminUser.class))).thenReturn(1);

        service.changePassword(1L, "old", "newpass1");

        ArgumentCaptor<AdminUser> patchCaptor = ArgumentCaptor.forClass(AdminUser.class);
        verify(adminUserMapper, times(1)).updateById(patchCaptor.capture());
        AdminUser patch = patchCaptor.getValue();
        assertEquals(1L, patch.getId());
        assertEquals("newHash", patch.getPasswordHash());
        assertNull(patch.getUsername());
        assertNull(patch.getName());
        assertNull(patch.getRole());
        assertNull(patch.getStatus());
        verify(passwordEncoder, times(1)).encode("newpass1");
        verify(passwordEncoder, times(1)).matches("old", "hash");
    }

    @Test
    @DisplayName("CP-1b 旧密码错误优先于新密码规则：新旧都不合法时先报「原密码不正确」")
    void changePasswordChecksOldPasswordBeforeNewPasswordRules() {
        when(adminUserMapper.selectById(1L)).thenReturn(
                admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED));
        when(passwordEncoder.matches("bad", "hash")).thenReturn(false);

        assertBizError(ResultCode.BIZ_ERROR, "原密码不正确",
                () -> service.changePassword(1L, "bad", "123"));

        verify(passwordEncoder, never()).encode(any());
        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
    }

    @ParameterizedTest(name = "oldPassword={0}, expectMatches={1}")
    @MethodSource("blankOrWrongOldPasswords")
    @DisplayName("CP-2 旧密码空白/错误：BIZ_ERROR「原密码不正确」，不 encode 不更新")
    void changePasswordRejectsBlankOrWrongOldPassword(String oldPassword, boolean expectMatches) {
        when(adminUserMapper.selectById(1L)).thenReturn(
                admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED));
        if (oldPassword != null && !oldPassword.isBlank()) {
            when(passwordEncoder.matches(oldPassword, "hash")).thenReturn(false);
        }

        assertBizError(ResultCode.BIZ_ERROR, "原密码不正确",
                () -> service.changePassword(1L, oldPassword, "newpass1"));

        if (expectMatches) {
            verify(passwordEncoder, times(1)).matches(oldPassword, "hash");
        } else {
            verifyNoInteractions(passwordEncoder);
        }
        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
    }

    @ParameterizedTest(name = "newPassword={0}")
    @MethodSource("invalidNewPasswords")
    @DisplayName("CP-3 新密码长度非法：PARAM_ERROR「密码长度为 6-32 位」，不 encode")
    void changePasswordRejectsInvalidNewPasswordLength(String newPassword) {
        when(adminUserMapper.selectById(1L)).thenReturn(
                admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED));
        when(passwordEncoder.matches("old", "hash")).thenReturn(true);

        assertBizError(ResultCode.PARAM_ERROR, "密码长度为 6-32 位",
                () -> service.changePassword(1L, "old", newPassword));

        verify(passwordEncoder, never()).encode(any());
        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
    }

    @Test
    @DisplayName("CP-4 新旧密码相同：BIZ_ERROR「新密码不能与原密码相同」，不 encode")
    void changePasswordRejectsSamePassword() {
        when(adminUserMapper.selectById(1L)).thenReturn(
                admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED));
        when(passwordEncoder.matches("oldpass1", "hash")).thenReturn(true);

        assertBizError(ResultCode.BIZ_ERROR, "新密码不能与原密码相同",
                () -> service.changePassword(1L, "oldpass1", "oldpass1"));

        verify(passwordEncoder, never()).encode(any());
        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
    }

    @ParameterizedTest(name = "adminId={0}")
    @MethodSource("invalidCurrentAdmins")
    @DisplayName("CP-5 当前账号失效：UNAUTHORIZED 文案，不校验/编码密码")
    void changePasswordRejectsInvalidCurrentAccount(Long adminId, AdminUser account) {
        if (adminId != null) {
            when(adminUserMapper.selectById(adminId)).thenReturn(account);
        }

        assertBizError(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录",
                () -> service.changePassword(adminId, "old", "newpass1"));

        verifyNoInteractions(passwordEncoder);
        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
    }

    // ------------------------------------------------------------------- list

    @Test
    @DisplayName("LS-1 正常分页：选 6 列、id 倒序、无 LIKE，映射为 AdminRow")
    void listMapsPageAndHidesPasswordHash() {
        AdminUser admin1 = admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED);
        AdminUser admin2 = admin(2L, "ops", "运营", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED);
        Page<AdminUser> page = new Page<>(1, 100);
        page.setTotal(250);
        page.setRecords(List.of(admin1, admin2));
        when(adminUserMapper.selectPage(any(), any())).thenReturn(page);
        PageQuery query = pageQuery("0", "1000");

        PageResult<AdminAccountService.AdminRow> result = service.list(null, query);

        assertEquals(List.of(rowOf(admin1), rowOf(admin2)), result.records());
        assertEquals(250L, result.total());
        assertEquals(1, result.page());
        assertEquals(100, result.size());
        assertTrue(result.hasMore());

        ArgumentCaptor<Page<AdminUser>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        ArgumentCaptor<Wrapper<AdminUser>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(adminUserMapper, times(1)).selectPage(pageCaptor.capture(), wrapperCaptor.capture());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(100L, pageCaptor.getValue().getSize());
        Wrapper<AdminUser> wrapper = wrapperCaptor.getValue();
        String select = wrapper.getSqlSelect();
        List<String> columns = Arrays.stream(select.split(","))
                .map(String::trim)
                .filter(column -> !column.isEmpty())
                .toList();
        AbstractWrapper<AdminUser, ?, ?> detail = detailOf(wrapper);
        String where = detail.getSqlSegment();
        assertEquals(6, columns.size(), "列表必须恰好查询 6 列");
        assertEquals(Set.of("id", "username", "name", "role", "status", "created_at"), Set.copyOf(columns));
        assertTrue(columns.contains("name"));
        assertFalse(columns.contains("password_hash"), "列表不能查 passwordHash");
        assertFalse(columns.contains("updated_at"));
        assertTrue(detail.getParamNameValuePairs().isEmpty(), "无关键词时不应有绑定参数");
        assertTrue(where.toUpperCase().contains("ORDER BY ID DESC"));
        assertFalse(where.toUpperCase().contains("LIKE"));
    }

    @Test
    @DisplayName("LS-2 关键词 trim + OR：username/name LIKE 且参数不含首尾空格")
    void listAppliesTrimmedKeywordToBothColumns() {
        when(adminUserMapper.selectPage(any(), any())).thenReturn(emptyPage());

        service.list(" 张 ", pageQuery("1", "20"));

        ArgumentCaptor<Wrapper<AdminUser>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(adminUserMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        AbstractWrapper<AdminUser, ?, ?> wrapper = detailOf(wrapperCaptor.getValue());
        String where = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        assertTrue(hasColumnLike(where, "username"), "必须对 username 做 LIKE");
        assertTrue(hasColumnLike(where, "name"), "必须对独立列 name 做 LIKE，不能被 username 命中");
        assertEquals(2, params.size(), "只有 username/name 两个 LIKE 参数");
        assertTrue(params.values().stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .anyMatch(value -> value.contains("张") && value.equals(value.trim())));
        assertFalse(params.containsValue(" 张 "));
        assertFalse(params.containsValue("张 "));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("LS-3 空白关键词：不追加 LIKE，仍执行一次分页")
    void listWithoutKeywordHasNoLikeFilter(String keyword) {
        when(adminUserMapper.selectPage(any(), any())).thenReturn(emptyPage());

        PageResult<AdminAccountService.AdminRow> result = service.list(keyword, pageQuery("1", "20"));

        assertTrue(result.records().isEmpty());
        ArgumentCaptor<Wrapper<AdminUser>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(adminUserMapper, times(1)).selectPage(any(), wrapperCaptor.capture());
        assertFalse(detailOf(wrapperCaptor.getValue()).getSqlSegment().toUpperCase().contains("LIKE"));
    }

    @Test
    @DisplayName("LS-4 关键词超过 64：PARAM_ERROR「搜索关键词过长」，不查库")
    void listRejectsTooLongKeyword() {
        assertBizError(ResultCode.PARAM_ERROR, "搜索关键词过长",
                () -> service.list("k".repeat(65), pageQuery("1", "20")));

        verifyNoInteractions(adminUserMapper);
    }

    @Test
    @DisplayName("LS-5 末页边界：page*size >= total 时 hasMore=false")
    void listHasMoreFalseOnLastPage() {
        Page<AdminUser> page = new Page<>(2, 100);
        page.setTotal(150);
        page.setRecords(List.of(
                admin(1L, "admin", "管理员", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED)));
        when(adminUserMapper.selectPage(any(), any())).thenReturn(page);

        PageResult<AdminAccountService.AdminRow> result = service.list(null, pageQuery("2", "100"));

        assertEquals(150L, result.total());
        assertEquals(2, result.page());
        assertEquals(100, result.size());
        assertFalse(result.hasMore());
    }

    // ----------------------------------------------------------------- create

    @Test
    @DisplayName("CR-1 正常创建：trim 入参、只落 hash、status=0，返回回读行")
    void createPersistsTrimmedFieldsAndHash() {
        when(adminUserMapper.selectCount(any())).thenReturn(0L);
        when(passwordEncoder.encode("secret1")).thenReturn("hash");
        doAnswer(invocation -> {
            AdminUser row = invocation.getArgument(0);
            row.setId(10L);
            return 1;
        }).when(adminUserMapper).insert(any(AdminUser.class));
        AdminUser persisted = admin(10L, "newadmin", "张三", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED);
        when(adminUserMapper.selectById(10L)).thenReturn(persisted);

        AdminAccountService.AdminRow result = service.create("  newadmin ", "secret1", " 张三 ", 2);

        assertEquals(rowOf(persisted), result);
        ArgumentCaptor<Wrapper<AdminUser>> countCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(adminUserMapper, times(1)).selectCount(countCaptor.capture());
        AbstractWrapper<AdminUser, ?, ?> countWrapper = detailOf(countCaptor.getValue());
        assertTrue(countWrapper.getSqlSegment().contains("username"));
        assertEquals(1, countWrapper.getParamNameValuePairs().size(), "查重只按 username");
        assertTrue(countWrapper.getParamNameValuePairs().containsValue("newadmin"));
        assertFalse(countWrapper.getParamNameValuePairs().containsValue("  newadmin "));
        ArgumentCaptor<AdminUser> insertCaptor = ArgumentCaptor.forClass(AdminUser.class);
        verify(adminUserMapper, times(1)).insert(insertCaptor.capture());
        AdminUser inserted = insertCaptor.getValue();
        assertEquals("newadmin", inserted.getUsername());
        assertEquals("张三", inserted.getName());
        assertEquals("hash", inserted.getPasswordHash());
        assertEquals(2, inserted.getRole());
        assertEquals(0, inserted.getStatus());
        assertNull(inserted.getCreatedAt());
        verify(passwordEncoder, times(1)).encode("secret1");
        verify(adminUserMapper, times(1)).selectById(10L);
    }

    @Test
    @DisplayName("CR-2 预检重复：BIZ_ERROR「账号已存在」，不 encode 不 insert")
    void createRejectsExistingUsername() {
        when(adminUserMapper.selectCount(any())).thenReturn(1L);

        assertBizError(ResultCode.BIZ_ERROR, "账号已存在",
                () -> service.create("newadmin", "secret1", "张三", 2));

        verifyNoInteractions(passwordEncoder);
        verify(adminUserMapper, never()).insert(any(AdminUser.class));
    }

    @Test
    @DisplayName("CR-3 唯一键并发兜底：DuplicateKeyException 转 BIZ_ERROR「账号已存在」，不回读")
    void createTranslatesDuplicateKey() {
        when(adminUserMapper.selectCount(any())).thenReturn(0L);
        when(passwordEncoder.encode("secret1")).thenReturn("hash");
        doThrow(new DuplicateKeyException("dup")).when(adminUserMapper).insert(any(AdminUser.class));

        assertBizError(ResultCode.BIZ_ERROR, "账号已存在",
                () -> service.create("newadmin", "secret1", "张三", 2));

        verify(adminUserMapper, never()).selectById(any());
    }

    @ParameterizedTest(name = "username={0}, password={1}, name={2}, role={3}")
    @MethodSource("invalidCreateCommands")
    @DisplayName("CR-4 参数校验：按 username→password→name→role 顺序报 PARAM_ERROR")
    void createRejectsInvalidArguments(String username, String password, String name, Integer role,
                                       String expectedMessage) {
        assertBizError(ResultCode.PARAM_ERROR, expectedMessage,
                () -> service.create(username, password, name, role));

        verifyNoInteractions(adminUserMapper, passwordEncoder);
    }

    @Test
    @DisplayName("CR-5 插入后回读失败：NOT_FOUND「管理员不存在」，insert 已执行")
    void createFailsWhenReadBackMissing() {
        when(adminUserMapper.selectCount(any())).thenReturn(0L);
        when(passwordEncoder.encode("secret1")).thenReturn("hash");
        doAnswer(invocation -> {
            AdminUser row = invocation.getArgument(0);
            row.setId(10L);
            return 1;
        }).when(adminUserMapper).insert(any(AdminUser.class));
        when(adminUserMapper.selectById(10L)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "管理员不存在",
                () -> service.create("newadmin", "secret1", "张三", 2));

        verify(adminUserMapper, times(1)).insert(any(AdminUser.class));
    }

    @Test
    @DisplayName("CR-8 create 带事务：insert 与回读可整体回滚")
    void createIsTransactional() throws NoSuchMethodException {
        assertTrue(AdminAccountService.class
                .getMethod("create", String.class, String.class, String.class, Integer.class)
                .isAnnotationPresent(Transactional.class));
    }

    // ----------------------------------------------------------------- update

    @Test
    @DisplayName("UP-1 只改姓名（操作人=目标）：policy 收到当前角色/状态，patch 只带 name")
    void updateOnlyChangesName() {
        AdminUser target = admin(2L, "ops", "旧名", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED);
        AdminUser updated = admin(2L, "ops", "新名", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED);
        when(adminUserMapper.selectById(2L)).thenReturn(target, updated);
        when(adminUserMapper.updateById(any(AdminUser.class))).thenReturn(1);

        AdminAccountService.AdminRow result = service.update(2L, 2L, " 新名 ", null, null);

        assertEquals(rowOf(updated), result);
        verify(updatePolicy, times(1)).checkAllowed(same(target), eq(2L), eq(2L), eq(2), eq(0));
        ArgumentCaptor<AdminUser> patchCaptor = ArgumentCaptor.forClass(AdminUser.class);
        verify(adminUserMapper, times(1)).updateById(patchCaptor.capture());
        AdminUser patch = patchCaptor.getValue();
        assertEquals(2L, patch.getId());
        assertEquals("新名", patch.getName());
        assertNull(patch.getRole());
        assertNull(patch.getStatus());
        assertNull(patch.getUsername());
        assertNull(patch.getPasswordHash());
        verify(adminUserMapper, times(2)).selectById(2L);
    }

    @Test
    @DisplayName("UP-2 改角色 + 状态：policy 收到新值，patch 写 role/status")
    void updateChangesRoleAndStatus() {
        AdminUser target = admin(2L, "ops", "运营", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED);
        AdminUser updated = admin(2L, "ops", "运营", AdminUser.ROLE_SUPER, AdminUser.STATUS_DISABLED);
        when(adminUserMapper.selectById(2L)).thenReturn(target, updated);
        when(adminUserMapper.updateById(any(AdminUser.class))).thenReturn(1);

        AdminAccountService.AdminRow result = service.update(1L, 2L, null, 1, 1);

        assertEquals(rowOf(updated), result);
        verify(updatePolicy, times(1)).checkAllowed(same(target), eq(1L), eq(2L), eq(1), eq(1));
        ArgumentCaptor<AdminUser> patchCaptor = ArgumentCaptor.forClass(AdminUser.class);
        verify(adminUserMapper, times(1)).updateById(patchCaptor.capture());
        AdminUser patch = patchCaptor.getValue();
        assertEquals(2L, patch.getId());
        assertEquals("运营", patch.getName());
        assertEquals(1, patch.getRole());
        assertEquals(1, patch.getStatus());
    }

    @ParameterizedTest(name = "role={0}, status={1}, message={2}")
    @MethodSource("invalidUpdateFields")
    @DisplayName("UP-3 非法角色/状态：PARAM_ERROR，policy 与 update 都不执行")
    void updateRejectsInvalidRoleOrStatus(Integer role, Integer status, String expectedMessage) {
        when(adminUserMapper.selectById(2L)).thenReturn(
                admin(2L, "ops", "运营", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED));

        assertBizError(ResultCode.PARAM_ERROR, expectedMessage,
                () -> service.update(1L, 2L, null, role, status));

        verifyNoInteractions(updatePolicy);
        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
    }

    @ParameterizedTest(name = "name={0}")
    @MethodSource("invalidUpdateNames")
    @DisplayName("UP-3b 非法姓名：PARAM_ERROR「姓名长度为 1-32 个字符」，policy/update 不执行")
    void updateRejectsInvalidName(String name) {
        when(adminUserMapper.selectById(2L)).thenReturn(
                admin(2L, "ops", "运营", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED));

        assertBizError(ResultCode.PARAM_ERROR, "姓名长度为 1-32 个字符",
                () -> service.update(1L, 2L, name, null, null));

        verifyNoInteractions(updatePolicy);
        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
    }

    @Test
    @DisplayName("UP-5 当前 role/status 为脏 null：只改姓名不再被参数校验拦住")
    void updateIgnoresDirtyCurrentRoleAndStatus() {
        AdminUser target = new AdminUser();
        target.setId(2L);
        target.setUsername("ops");
        target.setName("旧名");
        AdminUser updated = new AdminUser();
        updated.setId(2L);
        updated.setUsername("ops");
        updated.setName("新名");
        when(adminUserMapper.selectById(2L)).thenReturn(target, updated);
        when(adminUserMapper.updateById(any(AdminUser.class))).thenReturn(1);

        AdminAccountService.AdminRow result = service.update(1L, 2L, " 新名 ", null, null);

        assertEquals(rowOf(updated), result);
        verify(adminUserMapper, times(1)).updateById(any(AdminUser.class));
    }

    @ParameterizedTest(name = "policyMessage={0}")
    @ValueSource(strings = {"不能修改自己的角色或状态", "不能禁用或降级最后一个超级管理员"})
    @DisplayName("UP-4 policy 拒绝：FORBIDDEN 原样上抛，不 update、不二次回读")
    void updatePropagatesPolicyRejection(String policyMessage) {
        when(adminUserMapper.selectById(2L)).thenReturn(
                admin(2L, "ops", "运营", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED));
        doThrow(new BizException(ResultCode.FORBIDDEN, policyMessage))
                .when(updatePolicy).checkAllowed(any(), any(), any(), anyInt(), anyInt());

        assertBizError(ResultCode.FORBIDDEN, policyMessage,
                () -> service.update(2L, 2L, "新名", 1, 0));

        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
        verify(adminUserMapper, times(1)).selectById(2L);
    }

    @Test
    @DisplayName("UP-5 目标不存在/adminId 为 null：NOT_FOUND「管理员不存在」，policy/update 不执行")
    void updateRejectsMissingTarget() {
        when(adminUserMapper.selectById(99L)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "管理员不存在", () -> service.update(1L, 99L, null, null, null));
        assertBizError(ResultCode.NOT_FOUND, "管理员不存在", () -> service.update(1L, null, null, null, null));

        verify(adminUserMapper, times(1)).selectById(99L);
        verifyNoInteractions(updatePolicy);
        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
    }

    // ---------------------------------------------------------- resetPassword

    @Test
    @DisplayName("RP-1 正常重置：不校验旧密码/状态，只 patch id + passwordHash")
    void resetPasswordHashesNewPassword() {
        AdminUser target = admin(3L, "finance", "财务", AdminUser.ROLE_FINANCE, AdminUser.STATUS_DISABLED);
        when(adminUserMapper.selectById(3L)).thenReturn(target);
        when(passwordEncoder.encode("newpass1")).thenReturn("newHash");
        when(adminUserMapper.updateById(any(AdminUser.class))).thenReturn(1);

        service.resetPassword(3L, "newpass1");

        ArgumentCaptor<AdminUser> patchCaptor = ArgumentCaptor.forClass(AdminUser.class);
        verify(adminUserMapper, times(1)).updateById(patchCaptor.capture());
        AdminUser patch = patchCaptor.getValue();
        assertEquals(3L, patch.getId());
        assertEquals("newHash", patch.getPasswordHash());
        assertNull(patch.getName());
        assertNull(patch.getRole());
        assertNull(patch.getStatus());
        verify(passwordEncoder, never()).matches(any(), any());
        verify(passwordEncoder, times(1)).encode("newpass1");
    }

    @Test
    @DisplayName("RP-2 目标不存在/adminId 为 null：NOT_FOUND「管理员不存在」，不 encode")
    void resetPasswordRejectsMissingTarget() {
        when(adminUserMapper.selectById(3L)).thenReturn(null);

        assertBizError(ResultCode.NOT_FOUND, "管理员不存在", () -> service.resetPassword(3L, "newpass1"));
        assertBizError(ResultCode.NOT_FOUND, "管理员不存在", () -> service.resetPassword(null, "newpass1"));

        verify(adminUserMapper, times(1)).selectById(3L);
        verifyNoInteractions(passwordEncoder);
        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
    }

    @ParameterizedTest(name = "newPassword={0}")
    @MethodSource("invalidNewPasswords")
    @DisplayName("RP-3 新密码非法：PARAM_ERROR「密码长度为 6-32 位」，不 encode")
    void resetPasswordRejectsInvalidPassword(String newPassword) {
        when(adminUserMapper.selectById(3L)).thenReturn(
                admin(3L, "finance", "财务", AdminUser.ROLE_FINANCE, AdminUser.STATUS_ENABLED));

        assertBizError(ResultCode.PARAM_ERROR, "密码长度为 6-32 位",
                () -> service.resetPassword(3L, newPassword));

        verifyNoInteractions(passwordEncoder);
        verify(adminUserMapper, never()).updateById(any(AdminUser.class));
    }

    // ---------------------------------------------------------------- helpers

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AbstractWrapper<AdminUser, ?, ?> detailOf(Wrapper<AdminUser> wrapper) {
        return (AbstractWrapper<AdminUser, ?, ?>) wrapper;
    }

    /**
     * 断言 WHERE 中存在独立的 {@code column LIKE ...} 条件，避免 {@code name} 被 {@code username} 子串命中。
     */
    private static boolean hasColumnLike(String where, String column) {
        return Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s+LIKE\\b",
                Pattern.CASE_INSENSITIVE).matcher(where).find();
    }

    private static AdminUser admin(long id, String username, String name, int role, Integer status) {
        AdminUser admin = new AdminUser();
        admin.setId(id);
        admin.setUsername(username);
        admin.setPasswordHash("hash");
        admin.setName(name);
        admin.setRole(role);
        admin.setStatus(status);
        admin.setCreatedAt(CREATED_AT);
        return admin;
    }

    private static AdminAccountService.AdminRow rowOf(AdminUser admin) {
        return new AdminAccountService.AdminRow(
                admin.getId(), admin.getUsername(), admin.getName(),
                admin.getRole(), admin.getStatus(), admin.getCreatedAt());
    }

    private static PageQuery pageQuery(String page, String size) {
        PageQuery query = new PageQuery();
        query.setPage(page);
        query.setSize(size);
        return query;
    }

    private static Page<AdminUser> emptyPage() {
        Page<AdminUser> page = new Page<>(1, 20);
        page.setTotal(0);
        page.setRecords(List.of());
        return page;
    }

    private static Stream<Arguments> blankOrWrongOldPasswords() {
        return Stream.of(
                Arguments.of((String) null, false),
                Arguments.of("", false),
                Arguments.of("  ", false),
                Arguments.of("bad", true));
    }

    private static Stream<Arguments> invalidNewPasswords() {
        return Stream.of(
                Arguments.of((String) null),
                Arguments.of("12345"),
                Arguments.of("p".repeat(33)));
    }

    private static Stream<Arguments> invalidCurrentAdmins() {
        return Stream.of(
                Arguments.of(1L, null),
                Arguments.of(1L, admin(1L, "admin", "管理员", AdminUser.ROLE_SUPER, AdminUser.STATUS_DISABLED)),
                Arguments.of((Long) null, null));
    }

    private static Stream<Arguments> invalidCreateCommands() {
        return Stream.of(
                Arguments.of(null, null, null, null, "账号长度为 3-32 位"),
                Arguments.of(null, "secret1", "张三", 2, "账号长度为 3-32 位"),
                Arguments.of("", "secret1", "张三", 2, "账号长度为 3-32 位"),
                Arguments.of("ab", "secret1", "张三", 2, "账号长度为 3-32 位"),
                Arguments.of("u".repeat(33), "secret1", "张三", 2, "账号长度为 3-32 位"),
                Arguments.of("newadmin", null, null, null, "密码长度为 6-32 位"),
                Arguments.of("newadmin", null, "张三", 2, "密码长度为 6-32 位"),
                Arguments.of("newadmin", "12345", "张三", 2, "密码长度为 6-32 位"),
                Arguments.of("newadmin", "p".repeat(33), "张三", 2, "密码长度为 6-32 位"),
                Arguments.of("newadmin", "secret1", null, null, "姓名长度为 1-32 个字符"),
                Arguments.of("newadmin", "secret1", null, 2, "姓名长度为 1-32 个字符"),
                Arguments.of("newadmin", "secret1", "", 2, "姓名长度为 1-32 个字符"),
                Arguments.of("newadmin", "secret1", "  ", 2, "姓名长度为 1-32 个字符"),
                Arguments.of("newadmin", "secret1", "n".repeat(33), 2, "姓名长度为 1-32 个字符"),
                Arguments.of("newadmin", "secret1", "张三", null, "角色不正确"),
                Arguments.of("newadmin", "secret1", "张三", 0, "角色不正确"),
                Arguments.of("newadmin", "secret1", "张三", 4, "角色不正确"));
    }

    private static Stream<Arguments> invalidUpdateFields() {
        return Stream.of(
                Arguments.of(0, null, "角色不正确"),
                Arguments.of(4, null, "角色不正确"),
                Arguments.of(null, 2, "状态不正确"),
                Arguments.of(null, -1, "状态不正确"));
    }

    private static Stream<Arguments> invalidUpdateNames() {
        return Stream.of(
                Arguments.of(""),
                Arguments.of("   "),
                Arguments.of("n".repeat(33)));
    }
}
