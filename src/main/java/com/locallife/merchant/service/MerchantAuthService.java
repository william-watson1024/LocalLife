package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.auth.JwtUtil;
import com.locallife.auth.sms.SmsService;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.entity.MerchantStaff;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.merchant.mapper.MerchantStaffMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/**
 * 商户登录与自助注册。
 * <p>
 * 手机号在 merchant_staff 里唯一，直接按手机号取人再比密码；
 * 账号不存在和密码错误共用一句提示，避免用手机号探测账号。
 */
@Service
@RequiredArgsConstructor
public class MerchantAuthService {

    /** 已注册与并发撞唯一键共用一句提示：注册即登录，没有必要区分是哪一次请求写进去的。 */
    private static final String PHONE_TAKEN = "该手机号已注册商家账号，请直接登录";

    private final MerchantStaffMapper staffMapper;
    private final MerchantMapper merchantMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final SmsService smsService;

    public record LoginResult(
            String token,
            Long staffId,
            Long merchantId,
            String merchantName,
            String name,
            Integer role) {}

    /**
     * 注册结果：入驻需要平台审核，<b>注册不再签发 token</b>，只回待审核状态。
     * 前端据此展示「审核中」，审核通过后再走登录拿 token。
     */
    public record RegisterResult(Long merchantId, String merchantName, Integer auditStatus) {}

    /** 自助注册入参：验证码与门店基础资料，校验仍在 Controller 的 {@code RegisterReq} 上做。 */
    public record RegisterCommand(
            String phone,
            String code,
            String password,
            String storeName,
            String category,
            String address) {}

    public LoginResult login(String phone, String password) {
        MerchantStaff staff = requireMatchedStaff(phone, password);
        // 密码对了才给「被禁用」这类更具体的提示，否则等于告诉别人这个号存在
        requireStaffEnabled(staff);
        Merchant merchant = requireActiveMerchant(staff.getMerchantId());
        // 入住审核在账号状态之后：审核未通过的店也不该能进后台
        requireAudited(merchant);

        String token = jwtUtil.generateMerchant(staff.getId(), staff.getMerchantId(), staff.getPhone());
        return new LoginResult(token, staff.getId(), staff.getMerchantId(),
                merchant.getName(), staff.getName(), staff.getRole());
    }

    /** 账号不存在与密码错误共用同一句提示，避免用手机号探测账号。 */
    private MerchantStaff requireMatchedStaff(String phone, String password) {
        MerchantStaff staff = staffMapper.selectOne(
                new LambdaQueryWrapper<MerchantStaff>().eq(MerchantStaff::getPhone, phone));
        if (staff == null || !passwordEncoder.matches(password, staff.getPasswordHash())) {
            throw new BizException(ResultCode.LOGIN_FAILED, "手机号或密码错误");
        }
        return staff;
    }

    private static void requireStaffEnabled(MerchantStaff staff) {
        if (staff.getStatus() == null || staff.getStatus() != MerchantStaff.ENABLED) {
            throw new BizException(ResultCode.LOGIN_FAILED, "账号已被禁用");
        }
    }

    /** 商户账号（平台维度）停用后不允许登录，返回的店铺信息用于签发 token 后组装结果。 */
    private Merchant requireActiveMerchant(Long merchantId) {
        Merchant merchant = merchantMapper.selectById(merchantId);
        if (merchant == null || merchant.getStatus() == null || merchant.getStatus() != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "商户已停用");
        }
        return merchant;
    }

    /**
     * 入驻审核闸门：只放行 {@link Merchant#AUDIT_APPROVED}。
     * <p>
     * {@code auditStatus} 为 null 时放行：这一列是后加的，历史数据由迁移脚本回填成 1，
     * 正常不会读到 null；真的读到就按「加列之前就存在的老商家」处理，不能把老店挡在门外。
     * 待审核给「请耐心等待」，驳回把管理员填的原因带出来，商家才知道要改什么。
     * 错误码用 BIZ_ERROR，与「商户已停用」同为商户维度状态，不额外泄露账号是否存在。
     */
    private static void requireAudited(Merchant merchant) {
        Integer auditStatus = merchant.getAuditStatus();
        if (auditStatus == null || auditStatus == Merchant.AUDIT_APPROVED) {
            return;
        }
        if (auditStatus == Merchant.AUDIT_REJECTED) {
            String remark = merchant.getAuditRemark();
            String suffix = remark == null || remark.isBlank() ? "" : "：" + remark;
            throw new BizException(ResultCode.BIZ_ERROR, "入驻申请已被驳回" + suffix);
        }
        throw new BizException(ResultCode.BIZ_ERROR, "入驻申请审核中，请耐心等待");
    }

    /**
     * 修改当前员工密码。
     * <p>
     * 只认 token 里的 staffId：入参没有 id，避免改到别人。旧密码用 {@code matches} 校验，
     * 错误给一句可读提示而不是抛 500，也不复用登录失败提示（这里已经通过 token 认证）。
     * <p>
     * 项目 JWT 无状态、不带版本号，也没有黑名单：改密后旧 token 在过期前仍然有效，
     * 其他设备不会被踢下线。本期不做 token 版本号，这里只落新的 password_hash。
     */
    public void changePassword(Long staffId, String oldPassword, String newPassword) {
        if (staffId == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录");
        }
        MerchantStaff staff = staffMapper.selectById(staffId);
        if (staff == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "登录状态已失效，请重新登录");
        }
        if (!passwordEncoder.matches(oldPassword, staff.getPasswordHash())) {
            throw new BizException(ResultCode.BIZ_ERROR, "原密码不正确");
        }

        // MyBatis-Plus updateById 默认忽略 null 字段，只会 SET password_hash + updated_at
        MerchantStaff update = new MerchantStaff();
        update.setId(staffId);
        update.setPasswordHash(passwordEncoder.encode(newPassword));
        staffMapper.updateById(update);
    }

    /**
     * 商家自助注册：注册后进入<b>待审核</b>，不签发 token，审核通过后才能登录。
     * <p>
     * 账号状态直接是 1（账号本身不封禁），但入驻审核是 0（待审核）、开业状态是 0（待开业）：
     * 审核管「能不能进后台」，开业管「C 端能不能看到」，三个状态各管一段，互不替代。
     * <p>
     * 顺序是先验码、再查重：验证码一次性，没拿到码的人没法从「手机号已注册」这个提示里
     * 探测别人是否已经开店；这也和 C 端 {@code UserService.register} 保持一致。
     * <p>
     * 整个建店 + 建店长放在一个事务里，任何一步失败都不会留下没有店长的空店铺。
     * 查重之后仍可能被并发请求穿过，merchant_staff.uk_phone 是最后一道兜底，
     * 撞键时转成和查重完全相同的提示，不让 1062 以 500 的形态漏出去。
     */
    @Transactional
    public RegisterResult register(RegisterCommand cmd) {
        smsService.verifyCode(cmd.phone(), cmd.code());

        Long exists = staffMapper.selectCount(
                new LambdaQueryWrapper<MerchantStaff>().eq(MerchantStaff::getPhone, cmd.phone()));
        if (exists != null && exists > 0) {
            throw new BizException(ResultCode.BIZ_ERROR, PHONE_TAKEN);
        }

        Merchant merchant = new Merchant();
        merchant.setName(cmd.storeName().trim());
        merchant.setCategory(cmd.category().trim());
        merchant.setAddress(cmd.address().trim());
        merchant.setPhone(cmd.phone());
        merchant.setBusinessHours("");
        merchant.setTags("");
        merchant.setAvgPrice(BigDecimal.ZERO);
        // 新店没有真实评价，展示「暂无评分」，不能假装 5.0
        merchant.setRating(BigDecimal.ZERO);
        merchant.setHasPrivateRoom(0);
        merchant.setMetroDistanceM(0);
        merchant.setSpicyLevel(0);
        // status 是平台账号状态：账号本身正常，但入驻还没审核，进不进得来看 audit_status
        merchant.setStatus(1);
        // 入驻审核：注册即待审核，管理端 /api/admin/merchants/{id}/audit 决定通过还是驳回
        merchant.setAuditStatus(Merchant.AUDIT_PENDING);
        // 开业状态待完善：C 端在商家点击「开业」前不展示
        merchant.setOpenStatus(0);
        merchantMapper.insert(merchant);

        MerchantStaff staff = new MerchantStaff();
        staff.setMerchantId(merchant.getId());
        staff.setPhone(cmd.phone());
        staff.setName("店长");
        // 自助注册的人就是这家店的第一任店长，显式落 role，别依赖数据库默认值
        staff.setRole(MerchantStaff.ROLE_OWNER);
        staff.setPasswordHash(passwordEncoder.encode(cmd.password()));
        staff.setStatus(MerchantStaff.ENABLED);
        try {
            staffMapper.insert(staff);
        } catch (DataIntegrityViolationException e) {
            // 唯一键兜底：MyBatis 可能翻译成 DuplicateKeyException 或更宽的 DataIntegrityViolationException，
            // 这里按父类接住，转成和查重完全相同的提示；抛出去让事务连 merchant 一起回滚
            throw new BizException(ResultCode.BIZ_ERROR, PHONE_TAKEN);
        }

        // 审核通过前不签 token：这里只回待审核状态，登录统一由 login 把关
        return new RegisterResult(merchant.getId(), merchant.getName(), Merchant.AUDIT_PENDING);
    }
}
