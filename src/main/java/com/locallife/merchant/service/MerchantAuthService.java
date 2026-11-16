package com.locallife.merchant.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.locallife.auth.JwtUtil;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.entity.MerchantStaff;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.merchant.mapper.MerchantStaffMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 商户登录。
 * <p>
 * 手机号在 merchant_staff 里唯一，直接按手机号取人再比密码；
 * 账号不存在和密码错误共用一句提示，避免用手机号探测账号。
 */
@Service
@RequiredArgsConstructor
public class MerchantAuthService {

    private final MerchantStaffMapper staffMapper;
    private final MerchantMapper merchantMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;

    public record LoginResult(
            String token,
            Long staffId,
            Long merchantId,
            String merchantName,
            String name) {}

    public LoginResult login(String phone, String password) {
        MerchantStaff staff = staffMapper.selectOne(
                new LambdaQueryWrapper<MerchantStaff>().eq(MerchantStaff::getPhone, phone));
        if (staff == null || !passwordEncoder.matches(password, staff.getPasswordHash())) {
            throw new BizException(ResultCode.LOGIN_FAILED, "手机号或密码错误");
        }

        // 密码对了才给「被禁用」这类更具体的提示，否则等于告诉别人这个号存在
        if (staff.getStatus() == null || staff.getStatus() != MerchantStaff.ENABLED) {
            throw new BizException(ResultCode.LOGIN_FAILED, "账号已被禁用");
        }

        Merchant merchant = merchantMapper.selectById(staff.getMerchantId());
        if (merchant == null || merchant.getStatus() == null || merchant.getStatus() != 1) {
            throw new BizException(ResultCode.BIZ_ERROR, "商户已停用");
        }

        String token = jwtUtil.generateMerchant(staff.getId(), staff.getMerchantId(), staff.getPhone());
        return new LoginResult(token, staff.getId(), staff.getMerchantId(), merchant.getName(), staff.getName());
    }
}
