package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.common.web.AccountRequestConstraints.StaffRole;
import com.locallife.common.web.AccountRequestConstraints.StatusFlag;
import com.locallife.merchant.entity.MerchantStaff;
import com.locallife.merchant.mapper.MerchantStaffMapper;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * 商户店员管理（店长专属）。
 * <p>
 * merchantId 永远由 Controller 从商户 token（{@link com.locallife.auth.MerchantContext}）取，
 * 请求体里没有 merchantId；每次按 id 操作前都回库确认目标员工属于本店，跨店一律按
 * 「员工不存在」处理，不暴露别家员工是否存在。
 * <p>
 * 密码只落 BCrypt hash，列表 DTO 不含 passwordHash。
 * <p>
 * 最后一个店长的保护在更新时做：禁用/降级店长前先数本店还有没有其他启用店长，
 * 没有就拒绝，避免把店铺管理权限锁死。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MerchantStaffService {

    private static final String STAFF_NOT_FOUND = "员工不存在";
    private static final String PHONE_TAKEN = "该手机号已被使用";
    private static final String DATA_CONFLICT = "数据冲突，请检查填写内容";
    private static final String LAST_OWNER = "店铺至少需要保留一名店长";

    private final MerchantStaffMapper staffMapper;
    private final PasswordEncoder passwordEncoder;

    /** 对外只暴露必要字段，绝不带 passwordHash。 */
    public record StaffRow(
            Long id,
            String name,
            String phone,
            Integer role,
            Integer status,
            LocalDateTime createdAt) {}

    public record CreateStaffRequest(
            @NotBlank(message = "请输入手机号")
            @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确") String phone,
            @NotBlank(message = "请输入姓名")
            @Size(min = 1, max = 32, message = "姓名为 1-32 个字符") String name,
            @NotBlank(message = "请输入密码")
            @Size(min = 6, max = 32, message = "密码长度为 6-32 位") String password,
            @NotNull(message = "请选择角色")
            @StaffRole Integer role) {}

    /** PATCH 语义：三个字段都可选，传 null 表示不改。 */
    public record UpdateStaffRequest(
            @Size(min = 1, max = 32, message = "姓名为 1-32 个字符") String name,
            @StaffRole Integer role,
            @StatusFlag Integer status) {}

    public record ResetPasswordRequest(
            @NotBlank(message = "请输入新密码")
            @Size(min = 6, max = 32, message = "密码长度为 6-32 位") String newPassword) {}

    /** 本店员工列表，店长排在前面。 */
    public List<StaffRow> list(Long merchantId) {
        return staffMapper.selectList(new LambdaQueryWrapper<MerchantStaff>()
                        .eq(MerchantStaff::getMerchantId, merchantId)
                        .orderByAsc(MerchantStaff::getRole)
                        .orderByAsc(MerchantStaff::getId))
                .stream()
                .map(MerchantStaffService::toRow)
                .toList();
    }

    /** 新增店员/店长：手机号全局唯一，密码 BCrypt，账号默认启用（status=0）。 */
    @Transactional
    public StaffRow create(Long merchantId, CreateStaffRequest req) {
        String phone = req.phone().trim();
        Long exists = staffMapper.selectCount(
                new LambdaQueryWrapper<MerchantStaff>().eq(MerchantStaff::getPhone, phone));
        if (exists != null && exists > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, PHONE_TAKEN);
        }

        String name = req.name().trim();
        if (name.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "姓名为 1-32 个字符");
        }

        MerchantStaff staff = new MerchantStaff();
        staff.setMerchantId(merchantId);
        staff.setPhone(phone);
        staff.setName(name);
        staff.setPasswordHash(passwordEncoder.encode(req.password()));
        staff.setRole(req.role());
        staff.setStatus(MerchantStaff.ENABLED);
        try {
            staffMapper.insert(staff);
        } catch (DataIntegrityViolationException e) {
            // 完整性异常不一定是手机号唯一键（也可能是字段超长/空值），不能都报“手机号已被使用”
            log.warn("[商家员工] 新增员工数据完整性冲突 merchantId={} phone={}", merchantId, phone, e);
            throw new BizException(ResultCode.BIZ_ERROR, DATA_CONFLICT);
        }
        return toRow(staff);
    }

    /**
     * 改姓名/角色/状态。
     * <p>
     * 店长不能改自己的角色、不能禁用自己；任何会把本店最后一个启用店长降级或禁用的操作都拒绝。
     * 目标员工不存在或不属于本店，统一返回 NOT_FOUND。
     */
    @Transactional
    public StaffRow update(Long merchantId, Long operatorId, Long id, UpdateStaffRequest req) {
        MerchantStaff target = requireOwned(merchantId, id);
        String name = normalizeName(req.name());
        Integer newRole = req.role();
        Integer newStatus = req.status();

        requireSelfChangeAllowed(target, operatorId, newRole, newStatus);
        requireAnotherOwnerRemains(merchantId, target, newRole, newStatus);

        // 没有任何改动就不写库，省掉一次无意义的 UPDATE
        if (isNoChange(target, name, newRole, newStatus)) {
            return toRow(target);
        }

        staffMapper.updateById(buildPatch(target.getId(), name, newRole, newStatus));
        return toRow(requireUpdated(target.getId()));
    }

    /** 姓名为 null 表示不改；trim 后为空按校验失败处理，与请求体上的长度校验兜底一致。 */
    private static String normalizeName(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            throw new BizException(ResultCode.PARAM_ERROR, "姓名为 1-32 个字符");
        }
        return trimmed;
    }

    /** 店长不能改自己的角色、不能禁用自己。 */
    private static void requireSelfChangeAllowed(MerchantStaff target, Long operatorId,
                                                 Integer newRole, Integer newStatus) {
        if (!Objects.equals(target.getId(), operatorId)) {
            return;
        }
        if (newRole != null && !newRole.equals(target.getRole())) {
            throw new BizException(ResultCode.BIZ_ERROR, "不能修改自己的角色");
        }
        if (newStatus != null && newStatus == MerchantStaff.DISABLED) {
            throw new BizException(ResultCode.BIZ_ERROR, "不能禁用自己的账号");
        }
    }

    /** 任何会把本店最后一个启用店长降级或禁用的操作都拒绝，避免把店铺管理权限锁死。 */
    private void requireAnotherOwnerRemains(Long merchantId, MerchantStaff target,
                                            Integer newRole, Integer newStatus) {
        if (!isLosingOwner(target, newRole, newStatus)) {
            return;
        }
        Long otherOwners = staffMapper.selectCount(new LambdaQueryWrapper<MerchantStaff>()
                .eq(MerchantStaff::getMerchantId, merchantId)
                .eq(MerchantStaff::getRole, MerchantStaff.ROLE_OWNER)
                .eq(MerchantStaff::getStatus, MerchantStaff.ENABLED)
                .ne(MerchantStaff::getId, target.getId()));
        if (otherOwners == null || otherOwners == 0) {
            throw new BizException(ResultCode.BIZ_ERROR, LAST_OWNER);
        }
    }

    /** 本次修改是否会让一个「当前启用的店长」不再是启用店长。 */
    private static boolean isLosingOwner(MerchantStaff target, Integer newRole, Integer newStatus) {
        if (target.getRole() == null || target.getRole() != MerchantStaff.ROLE_OWNER
                || target.getStatus() == null || target.getStatus() != MerchantStaff.ENABLED) {
            // 目标本来就不是启用店长，降级/禁用不会减少可用店长数量
            return false;
        }
        return (newRole != null && newRole != MerchantStaff.ROLE_OWNER)
                || (newStatus != null && newStatus == MerchantStaff.DISABLED);
    }

    /** 三个字段都没传，或传的值与当前值一致，都视为“没有改动”。 */
    private static boolean isNoChange(MerchantStaff target, String name,
                                      Integer newRole, Integer newStatus) {
        boolean nameSame = name == null || name.equals(target.getName());
        boolean roleSame = newRole == null || newRole.equals(target.getRole());
        boolean statusSame = newStatus == null || newStatus.equals(target.getStatus());
        return nameSame && roleSame && statusSame;
    }

    private static MerchantStaff buildPatch(Long id, String name, Integer role, Integer status) {
        MerchantStaff patch = new MerchantStaff();
        patch.setId(id);
        patch.setName(name);
        patch.setRole(role);
        patch.setStatus(status);
        return patch;
    }

    private MerchantStaff requireUpdated(Long id) {
        MerchantStaff updated = staffMapper.selectById(id);
        if (updated == null) {
            throw new BizException(ResultCode.NOT_FOUND, STAFF_NOT_FOUND);
        }
        return updated;
    }

    /** 店长重置本店员工密码；目标员工不存在或不属于本店统一 NOT_FOUND。 */
    @Transactional
    public void resetPassword(Long merchantId, Long id, String newPassword) {
        MerchantStaff target = requireOwned(merchantId, id);

        MerchantStaff patch = new MerchantStaff();
        patch.setId(target.getId());
        patch.setPasswordHash(passwordEncoder.encode(newPassword));
        staffMapper.updateById(patch);
    }

    private MerchantStaff requireOwned(Long merchantId, Long id) {
        MerchantStaff staff = id == null ? null : staffMapper.selectById(id);
        if (staff == null || !Objects.equals(staff.getMerchantId(), merchantId)) {
            throw new BizException(ResultCode.NOT_FOUND, STAFF_NOT_FOUND);
        }
        return staff;
    }

    private static StaffRow toRow(MerchantStaff staff) {
        return new StaffRow(staff.getId(), staff.getName(), staff.getPhone(),
                staff.getRole(), staff.getStatus(), staff.getCreatedAt());
    }
}
