package com.locallife.admin.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.admin.entity.AdminUser;
import com.locallife.admin.mapper.AdminUserMapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * 管理端账号修改的保护规则（从 {@link AdminAccountService#update} 拆出，主流程只做编排）：
 * <ul>
 *   <li>不能修改自己的角色/状态（改了会把自己锁在门外）；改自己的展示名允许；</li>
 *   <li>不能把最后一个「启用中的超级管理员」降级或禁用。</li>
 * </ul>
 * 最后一条用 {@code SELECT ... FOR UPDATE} 锁住当前所有启用 SUPER，避免两个超级管理员
 * 并发互降后平台一个超管都不剩；调用方必须处于事务中，本类才能借用同一事务连接加锁。
 */
@Component
@RequiredArgsConstructor
public class AdminAccountUpdatePolicy {

    private final AdminUserMapper adminUserMapper;

    /**
     * 校验本次修改是否被禁止，只读不写。
     *
     * @param target     修改前的账号行（由调用方按 adminId 查出）
     * @param operatorId 当前登录管理员
     * @param adminId    被修改账号 id
     * @param newRole    修改后的角色（未传时已由调用方回填当前值）
     * @param newStatus  修改后的状态（未传时已由调用方回填当前值）
     */
    public void checkAllowed(AdminUser target, Long operatorId, Long adminId,
                             int newRole, int newStatus) {
        if (changesOwnRoleOrStatus(target, operatorId, adminId, newRole, newStatus)) {
            throw new BizException(ResultCode.FORBIDDEN, "不能修改自己的角色或状态");
        }
        if (removesLastEnabledSuper(target, adminId, newRole, newStatus)) {
            throw new BizException(ResultCode.FORBIDDEN, "不能禁用或降级最后一个超级管理员");
        }
    }

    /** 自己改自己的角色/状态会把自己锁在门外；只改展示名不算。 */
    private boolean changesOwnRoleOrStatus(AdminUser target, Long operatorId, Long adminId,
                                           int newRole, int newStatus) {
        int currentRole = target.getRole() == null ? 0 : target.getRole();
        int currentStatus = target.getStatus() == null ? -1 : target.getStatus();
        boolean roleChanged = newRole != currentRole;
        boolean statusChanged = newStatus != currentStatus;
        return Objects.equals(operatorId, adminId) && (roleChanged || statusChanged);
    }

    /** 目标当前是启用中的 SUPER，且本次会降级/禁用，且再没有别的启用 SUPER。 */
    private boolean removesLastEnabledSuper(AdminUser target, Long adminId,
                                            int newRole, int newStatus) {
        if (!isEnabledSuper(target)) {
            return false;
        }
        boolean losesSuper = newRole != AdminUser.ROLE_SUPER
                || newStatus != AdminUser.STATUS_ENABLED;
        return losesSuper && !hasAnotherEnabledSuper(adminId);
    }

    private static boolean isEnabledSuper(AdminUser admin) {
        return admin.getRole() != null && admin.getRole() == AdminUser.ROLE_SUPER
                && admin.getStatus() != null && admin.getStatus() == AdminUser.STATUS_ENABLED;
    }

    /** 先锁住所有启用中的 SUPER 行再判断是否还有别人，调用方必须在事务中。 */
    private boolean hasAnotherEnabledSuper(Long excludeId) {
        return adminUserMapper.selectList(new LambdaQueryWrapper<AdminUser>()
                        .select(AdminUser::getId)
                        .eq(AdminUser::getRole, AdminUser.ROLE_SUPER)
                        .eq(AdminUser::getStatus, AdminUser.STATUS_ENABLED)
                        .last("FOR UPDATE"))
                .stream()
                .anyMatch(row -> !Objects.equals(row.getId(), excludeId));
    }
}
