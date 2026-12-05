package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.auth.JwtUtil;
import com.locallife.common.api.PageQuery;
import com.locallife.common.api.PageResult;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 管理端独立账号：登录、当前账号资料/改密，以及超级管理员侧的账号管理。
 * <p>
 * 和 C 端 {@code UserService} 完全分开：账号来自 {@code admin_user}，token 由
 * {@link JwtUtil#generateAdmin} 签发（type=admin），C 端 token 进不来，admin token 也进不了 C 端。
 * <p>
 * 角色语义（路径级权限由 {@code AdminPermissionInterceptor} 执行）：
 * <ul>
 *   <li>1 超级管理员：全部接口，含账号管理与审计日志；</li>
 *   <li>2 运营：用户、评价、商家、定向发券、平台券、平台活动与公告、售后工单；</li>
 *   <li>3 财务：退款、对账、结算。</li>
 * </ul>
 * <p>
 * 账号管理保护：不能改自己的角色/状态；不能把最后一个「启用中的超级管理员」降级或禁用。
 * 最后一条用 {@code SELECT ... FOR UPDATE} 锁住当前所有启用 SUPER，避免两个超级管理员
 * 并发互降后平台一个超管都不剩。密码只落 BCrypt hash，任何返回记录都不带 passwordHash。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminAccountService {

    private static final int USERNAME_MIN_LENGTH = 3;
    private static final int USERNAME_MAX_LENGTH = 32;
    private static final int PASSWORD_MIN_LENGTH = 6;
    private static final int PASSWORD_MAX_LENGTH = 32;
    private static final int NAME_MAX_LENGTH = 32;
    private static final int KEYWORD_MAX_LENGTH = 64;

    private final AdminUserMapper adminUserMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;

    /** 登录成功返回：token + 前端要展示的身份字段，不包含 passwordHash。 */
    public record LoginResult(String token, Long adminId, String username,
                              String name, Integer role) {}

    /** 当前管理员资料：{@code status} 供管理端展示账号状态，{@code createdAt} 只读。 */
    public record AdminProfile(Long adminId, String username, String name, Integer role,
                               Integer status, LocalDateTime createdAt) {}

    /** 账号列表行；分页接口不返回 passwordHash。 */
    public record AdminRow(Long adminId, String username, String name, Integer role,
                           Integer status, LocalDateTime createdAt) {}

    /**
     * 管理端登录：账号/密码错误给 LOGIN_FAILED（不能复用 401，否则前端会当成会话过期）；
     * 状态校验放在密码校验之后，只有知道密码的人才会看到「已被禁用」。
     */
    public LoginResult login(String username, String password) {
        String loginName = username == null ? "" : username.trim();
        AdminUser admin = adminUserMapper.selectOne(
                new LambdaQueryWrapper<AdminUser>().eq(AdminUser::getUsername, loginName));
        if (admin == null || !passwordEncoder.matches(password, admin.getPasswordHash())) {
            throw new BizException(ResultCode.LOGIN_FAILED, "账号或密码错误");
        }
        if (!isEnabled(admin)) {
            throw new BizException(ResultCode.LOGIN_FAILED, "账号已被禁用，请联系超级管理员");
        }
        return new LoginResult(
                jwtUtil.generateAdmin(admin.getId(), admin.getUsername()),
                admin.getId(),
                admin.getUsername(),
                admin.getName(),
                admin.getRole());
    }

    /** 当前登录管理员资料；管理员被删/被禁用时按会话失效处理。 */
    public AdminProfile profile(Long adminId) {
        return toProfile(requireCurrent(adminId));
    }

    /**
     * 修改自己的密码：旧密码用 BCrypt matches 校验，新旧不能相同。
     * <p>
     * 项目 JWT 无版本号/黑名单，改密后旧 token 在过期前仍然有效（和 C 端/商户改密一致）；
     * 下一次登录才必须使用新密码。
     */
    public void changePassword(Long adminId, String oldPassword, String newPassword) {
        AdminUser admin = requireCurrent(adminId);
        if (!StringUtils.hasText(oldPassword)
                || !passwordEncoder.matches(oldPassword, admin.getPasswordHash())) {
            throw new BizException(ResultCode.BIZ_ERROR, "原密码不正确");
        }
        requirePassword(newPassword);
        if (newPassword.equals(oldPassword)) {
            throw new BizException(ResultCode.BIZ_ERROR, "新密码不能与原密码相同");
        }

        AdminUser patch = new AdminUser();
        patch.setId(admin.getId());
        patch.setPasswordHash(passwordEncoder.encode(newPassword));
        adminUserMapper.updateById(patch);
        log.info("admin password changed, adminId={}", adminId);
    }

    /**
     * 账号分页：keyword 模糊匹配 username/name；按 id DESC。
     * 查询只 select 列表需要的列，password_hash 连读都不读。
     */
    public PageResult<AdminRow> list(String keyword, PageQuery query) {
        String kw = plainKeyword(keyword);
        LambdaQueryWrapper<AdminUser> wrapper = new LambdaQueryWrapper<AdminUser>()
                .select(AdminUser::getId, AdminUser::getUsername, AdminUser::getName,
                        AdminUser::getRole, AdminUser::getStatus, AdminUser::getCreatedAt)
                .orderByDesc(AdminUser::getId);
        if (kw != null) {
            wrapper.and(w -> w.like(AdminUser::getUsername, kw)
                    .or().like(AdminUser::getName, kw));
        }

        IPage<AdminUser> result = adminUserMapper.selectPage(query.toPage(), wrapper);
        Page<AdminRow> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        out.setRecords(result.getRecords().stream().map(AdminAccountService::toRow).toList());
        return PageResult.of(out);
    }

    /**
     * 新建管理员：username 3-32 且唯一，password 6-32，name 1-32，role 1-3。
     * 唯一键冲突（并发创建同名）也转成可读的业务错误，不把 500 抛给前端。
     */
    public AdminRow create(String username, String password, String name, Integer role) {
        String loginName = requireUsername(username);
        requirePassword(password);
        String displayName = requireName(name);
        requireRole(role);

        Long exists = adminUserMapper.selectCount(
                new LambdaQueryWrapper<AdminUser>().eq(AdminUser::getUsername, loginName));
        if (exists != null && exists > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, "账号已存在");
        }

        AdminUser row = new AdminUser();
        row.setUsername(loginName);
        row.setPasswordHash(passwordEncoder.encode(password));
        row.setName(displayName);
        row.setRole(role);
        row.setStatus(AdminUser.STATUS_ENABLED);
        try {
            adminUserMapper.insert(row);
        } catch (DuplicateKeyException e) {
            throw new BizException(ResultCode.BIZ_ERROR, "账号已存在");
        }
        return toRow(requireById(row.getId()));
    }

    /**
     * 修改账号的 name/role/status（字段为空表示不改）。
     * <p>
     * 保护规则：
     * <ul>
     *   <li>不能修改自己的角色/状态（改了会把自己锁在门外）；改自己的展示名允许；</li>
     *   <li>不能把最后一个「启用中的超级管理员」降级或禁用；</li>
     *   <li>目标不存在 404「管理员不存在」。</li>
     * </ul>
     * 只更新确实变化的字段，未变化的字段保持原值。
     */
    @Transactional
    public AdminRow update(Long operatorId, Long adminId, String name,
                           Integer role, Integer status) {
        AdminUser target = requireById(adminId);
        int currentRole = target.getRole() == null ? 0 : target.getRole();
        int currentStatus = target.getStatus() == null ? -1 : target.getStatus();

        String newName = target.getName();
        if (name != null) {
            newName = requireName(name);
        }
        int newRole = role == null ? currentRole : role;
        int newStatus = status == null ? currentStatus : status;
        requireRole(newRole);
        requireStatus(newStatus);

        boolean roleChanged = newRole != currentRole;
        boolean statusChanged = newStatus != currentStatus;
        boolean self = Objects.equals(operatorId, adminId);

        if (self && (roleChanged || statusChanged)) {
            throw new BizException(ResultCode.FORBIDDEN, "不能修改自己的角色或状态");
        }
        if (isEnabledSuper(target)
                && (newRole != AdminUser.ROLE_SUPER || newStatus != AdminUser.STATUS_ENABLED)
                && !hasAnotherEnabledSuper(adminId)) {
            throw new BizException(ResultCode.FORBIDDEN, "不能禁用或降级最后一个超级管理员");
        }

        AdminUser patch = new AdminUser();
        patch.setId(adminId);
        patch.setName(newName);
        if (roleChanged) {
            patch.setRole(newRole);
        }
        if (statusChanged) {
            patch.setStatus(newStatus);
        }
        adminUserMapper.updateById(patch);
        return toRow(requireById(adminId));
    }

    /** 超级管理员重置任意账号密码；只落新 hash，旧 token 在过期前仍有效（JWT 无版本号）。 */
    public void resetPassword(Long adminId, String newPassword) {
        AdminUser admin = requireById(adminId);
        requirePassword(newPassword);

        AdminUser patch = new AdminUser();
        patch.setId(admin.getId());
        patch.setPasswordHash(passwordEncoder.encode(newPassword));
        adminUserMapper.updateById(patch);
        log.info("admin password reset, adminId={}", adminId);
    }

    private AdminUser requireCurrent(Long adminId) {
        AdminUser admin = adminId == null ? null : adminUserMapper.selectById(adminId);
        if (admin == null || !isEnabled(admin)) {
            // token 验签通过但账号被删/被禁用：按会话失效处理
            throw new BizException(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录");
        }
        return admin;
    }

    private AdminUser requireById(Long adminId) {
        AdminUser admin = adminId == null ? null : adminUserMapper.selectById(adminId);
        if (admin == null) {
            throw new BizException(ResultCode.NOT_FOUND, "管理员不存在");
        }
        return admin;
    }

    /**
     * 最后一个启用 SUPER 的保护：先锁住所有启用中的 SUPER 行再判断。
     * 调用方必须处于事务中（{@link #update} 已标注 @Transactional）。
     */
    private boolean hasAnotherEnabledSuper(Long excludeId) {
        return adminUserMapper.selectList(new LambdaQueryWrapper<AdminUser>()
                        .select(AdminUser::getId)
                        .eq(AdminUser::getRole, AdminUser.ROLE_SUPER)
                        .eq(AdminUser::getStatus, AdminUser.STATUS_ENABLED)
                        .last("FOR UPDATE"))
                .stream()
                .anyMatch(row -> !Objects.equals(row.getId(), excludeId));
    }

    private static boolean isEnabled(AdminUser admin) {
        return admin.getStatus() != null && admin.getStatus() == AdminUser.STATUS_ENABLED;
    }

    private static boolean isEnabledSuper(AdminUser admin) {
        return admin.getRole() != null && admin.getRole() == AdminUser.ROLE_SUPER && isEnabled(admin);
    }

    private static AdminProfile toProfile(AdminUser admin) {
        return new AdminProfile(
                admin.getId(),
                admin.getUsername(),
                admin.getName(),
                admin.getRole(),
                admin.getStatus(),
                admin.getCreatedAt());
    }

    private static AdminRow toRow(AdminUser admin) {
        return new AdminRow(
                admin.getId(),
                admin.getUsername(),
                admin.getName(),
                admin.getRole(),
                admin.getStatus(),
                admin.getCreatedAt());
    }

    private static String requireUsername(String username) {
        String value = username == null ? "" : username.trim();
        if (value.length() < USERNAME_MIN_LENGTH || value.length() > USERNAME_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "账号长度为 3-32 位");
        }
        return value;
    }

    private static void requirePassword(String password) {
        if (password == null
                || password.length() < PASSWORD_MIN_LENGTH
                || password.length() > PASSWORD_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "密码长度为 6-32 位");
        }
    }

    private static String requireName(String name) {
        String value = name == null ? "" : name.trim();
        if (value.isEmpty() || value.length() > NAME_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "姓名长度为 1-32 个字符");
        }
        return value;
    }

    private static void requireRole(Integer role) {
        if (role == null || (role != AdminUser.ROLE_SUPER
                && role != AdminUser.ROLE_OPERATOR
                && role != AdminUser.ROLE_FINANCE)) {
            throw new BizException(ResultCode.PARAM_ERROR, "角色不正确");
        }
    }

    private static void requireStatus(Integer status) {
        if (status == null || (status != AdminUser.STATUS_ENABLED
                && status != AdminUser.STATUS_DISABLED)) {
            throw new BizException(ResultCode.PARAM_ERROR, "状态不正确");
        }
    }

    private static String plainKeyword(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.length() > KEYWORD_MAX_LENGTH) {
            throw new BizException(ResultCode.PARAM_ERROR, "搜索关键词过长");
        }
        return kw;
    }
}
