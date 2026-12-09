package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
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
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * 管理员账号修改保护策略的单元测试：不能改自己，且不能把最后一个「启用中的超管」降级/禁用。
 * <p>
 * 本类此前只被 {@code AdminAccountServiceTest} 整体 mock，零覆盖。矩阵重点锁：
 * ① 自查只看 role/status 是否变化（只改姓名放行）；② 双 null 的 operatorId/adminId 因 `Objects.equals` 被当成「改自己」；
 * ③ 最后超管保护只在「目标是启用超管且本次会失去该身份」时才查库（`select id ... FOR UPDATE`）；
 * ④ `target` 的 null role/status 分别按 0 / -1 处理。
 */
class AdminAccountUpdatePolicyTest {

    private static final Long ADMIN_ID = 1L;
    private static final Long OPERATOR_ID = 9L;
    private static final Long OTHER_SUPER_ID = 2L;

    private AdminUserMapper adminUserMapper;
    private AdminAccountUpdatePolicy policy;

    /**
     * 最后超管保护会构造 LambdaQueryWrapper&lt;AdminUser&gt;（select id + FOR UPDATE），必须先注册表元数据。
     */
    @BeforeAll
    static void initAdminUserTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), AdminUser.class);
    }

    @BeforeEach
    void setUp() {
        adminUserMapper = mock(AdminUserMapper.class);
        policy = new AdminAccountUpdatePolicy(adminUserMapper);
    }

    // ------------------------------------------------------------- 自查保护

    @Test
    @DisplayName("P-1 无变化直接放行：role/status 都没变，不查库")
    void allowsUnchangedAccount() {
        assertDoesNotThrow(() -> policy.checkAllowed(admin(AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED),
                OPERATOR_ID, ADMIN_ID, AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED));

        verifyNoInteractions(adminUserMapper);
    }

    @Test
    @DisplayName("P-2 自己只改姓名：role/status 未变 → 放行，不查库")
    void allowsSelfWhenOnlyNameChanges() {
        assertDoesNotThrow(() -> policy.checkAllowed(admin(AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED),
                ADMIN_ID, ADMIN_ID, AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED));

        verifyNoInteractions(adminUserMapper);
    }

    @Test
    @DisplayName("P-3 自己改角色：403「不能修改自己的角色或状态」，不查库")
    void rejectsOwnRoleChange() {
        assertBizError(ResultCode.FORBIDDEN, "不能修改自己的角色或状态",
                () -> policy.checkAllowed(admin(AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED),
                        ADMIN_ID, ADMIN_ID, AdminUser.ROLE_FINANCE, AdminUser.STATUS_ENABLED));

        verifyNoInteractions(adminUserMapper);
    }

    @Test
    @DisplayName("P-4 自己改状态：同一 403 文案，不查库")
    void rejectsOwnStatusChange() {
        assertBizError(ResultCode.FORBIDDEN, "不能修改自己的角色或状态",
                () -> policy.checkAllowed(admin(AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED),
                        ADMIN_ID, ADMIN_ID, AdminUser.ROLE_OPERATOR, AdminUser.STATUS_DISABLED));

        verifyNoInteractions(adminUserMapper);
    }

    // -------------------------------------------------- 最后超管保护

    @Test
    @DisplayName("P-5 最后一个启用超管被降级：403「不能禁用或降级最后一个超级管理员」，查库 1 次")
    void rejectsDemotingLastEnabledSuper() {
        when(adminUserMapper.selectList(any())).thenReturn(List.of(adminWithId(ADMIN_ID)));

        assertBizError(ResultCode.FORBIDDEN, "不能禁用或降级最后一个超级管理员",
                () -> policy.checkAllowed(admin(AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED),
                        OPERATOR_ID, ADMIN_ID, AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED));

        AbstractWrapper<AdminUser, ?, ?> wrapper = captureSuperQuery();
        String where = wrapper.getSqlSegment();
        assertEquals(AdminUser.ROLE_SUPER, conditionValue(wrapper, "role", "="));
        assertEquals(AdminUser.STATUS_ENABLED, conditionValue(wrapper, "status", "="));
        assertEquals("id", wrapper.getSqlSelect(), "只查 id 即可判断是否还有别人");
        assertTrue(where.toUpperCase().contains("FOR UPDATE"), () -> "并发保护依赖 FOR UPDATE：" + where);
    }

    @Test
    @DisplayName("P-6 还有另一个启用超管：放行，查库 1 次")
    void allowsWhenAnotherEnabledSuperExists() {
        when(adminUserMapper.selectList(any())).thenReturn(List.of(adminWithId(ADMIN_ID), adminWithId(OTHER_SUPER_ID)));

        assertDoesNotThrow(() -> policy.checkAllowed(admin(AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED),
                OPERATOR_ID, ADMIN_ID, AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED));

        verify(adminUserMapper, times(1)).selectList(any());
    }

    @ParameterizedTest(name = "case={0}")
    @MethodSource("nonEnabledSupers")
    @DisplayName("P-7 目标不是启用中的超管：一律放行且 0 次查库")
    void skipsSuperProtectionForNonEnabledSupers(String caseName, Integer role, Integer status, int newRole,
                                                 int newStatus) {
        assertDoesNotThrow(() -> policy.checkAllowed(admin(role, status), OPERATOR_ID, ADMIN_ID, newRole, newStatus));

        verify(adminUserMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("P-8 双 null 被当作「自己」：operatorId/adminId 都为 null → 403 改自己文案，0 查询")
    void treatsBothNullIdsAsSelf() {
        assertBizError(ResultCode.FORBIDDEN, "不能修改自己的角色或状态",
                () -> policy.checkAllowed(admin(AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED), null, null,
                        AdminUser.ROLE_FINANCE, AdminUser.STATUS_ENABLED));

        verifyNoInteractions(adminUserMapper);
    }

    // ---------------------------------------------------------------- helpers

    private AbstractWrapper<AdminUser, ?, ?> captureSuperQuery() {
        ArgumentCaptor<Wrapper<AdminUser>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(adminUserMapper, times(1)).selectList(wrapperCaptor.capture());
        return (AbstractWrapper<AdminUser, ?, ?>) wrapperCaptor.getValue();
    }

    private static Object conditionValue(AbstractWrapper<?, ?, ?> wrapper, String column, String operator) {
        String segment = wrapper.getSqlSegment();
        java.util.regex.Matcher matcher = Pattern.compile("(?<![\\w])" + Pattern.quote(column) + "\\s*"
                        + Pattern.quote(operator) + "\\s*#\\{[^}]*?\\.(\\w+)}")
                .matcher(segment);
        assertTrue(matcher.find(), () -> "找不到条件 " + column + operator + "：" + segment);
        return wrapper.getParamNameValuePairs().get(matcher.group(1));
    }

    private static BizException assertBizError(ResultCode code, String message, Executable action) {
        BizException thrown = assertThrows(BizException.class, action);
        assertEquals(code.getCode(), thrown.getCode());
        assertEquals(message, thrown.getMessage());
        return thrown;
    }

    private static AdminUser admin(Integer role, Integer status) {
        return adminWithId(ADMIN_ID, role, status);
    }

    private static AdminUser adminWithId(Long id) {
        return adminWithId(id, AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED);
    }

    private static AdminUser adminWithId(Long id, Integer role, Integer status) {
        AdminUser user = new AdminUser();
        user.setId(id);
        user.setUsername("admin" + id);
        user.setName("管理员" + id);
        user.setRole(role);
        user.setStatus(status);
        return user;
    }

    private static Stream<Arguments> nonEnabledSupers() {
        return Stream.of(
                Arguments.of("普通角色试图升超管", AdminUser.ROLE_OPERATOR, AdminUser.STATUS_ENABLED,
                        AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED),
                Arguments.of("超管已禁用", AdminUser.ROLE_SUPER, AdminUser.STATUS_DISABLED,
                        AdminUser.ROLE_SUPER, AdminUser.STATUS_DISABLED),
                Arguments.of("role/status 均为 null", null, null, AdminUser.ROLE_SUPER, AdminUser.STATUS_ENABLED));
    }
}
