package com.locallife.merchant.auth;

import com.locallife.auth.MerchantLogin;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.merchant.entity.Merchant;
import com.locallife.merchant.entity.MerchantStaff;
import com.locallife.merchant.mapper.MerchantMapper;
import com.locallife.merchant.mapper.MerchantStaffMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 商户身份二次校验。
 * <p>
 * token 只证明「签发时是谁」，不证明「现在还能不能用」。每次请求都回库查一次：
 * 员工被禁用、换店、商户停用，旧 token 当场作废。
 * 这些是主键查询，代价可以忽略。
 * <p>
 * 返回值是库里的员工记录：拦截器要用它的 role 判断店长/店员，
 * 而不是用 token 里签发时的旧角色。
 */
@Component
@RequiredArgsConstructor
public class MerchantGuard {

    private final MerchantStaffMapper staffMapper;
    private final MerchantMapper merchantMapper;

    public MerchantStaff check(MerchantLogin login) {
        if (login == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "missing merchant token");
        }

        MerchantStaff staff = staffMapper.selectById(login.staffId());
        if (staff == null || staff.getStatus() == null || staff.getStatus() != MerchantStaff.ENABLED) {
            throw new BizException(ResultCode.UNAUTHORIZED, "商户账号不可用，请重新登录");
        }

        // 员工被调去别的店后，旧 token 里的 merchantId 必须失效
        if (!login.merchantId().equals(staff.getMerchantId())) {
            throw new BizException(ResultCode.UNAUTHORIZED, "商户登录信息已失效，请重新登录");
        }

        Merchant merchant = merchantMapper.selectById(login.merchantId());
        if (merchant == null || merchant.getStatus() == null || merchant.getStatus() != 1) {
            throw new BizException(ResultCode.UNAUTHORIZED, "商户已停用");
        }

        return staff;
    }
}
