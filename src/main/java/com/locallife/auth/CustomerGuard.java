package com.locallife.auth;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * C 端「购买侧」身份校验：管理员不能下单、加购、支付。
 * <p>
 * 管理端和用户端分离后，管理员只应该做运营（退款、对账、结算、商家管理），
 * 不应该产生购买行为。这个校验和 {@code AdminGuard} 正好相反：
 * {@code AdminGuard} 拦住非管理员进管理接口，这里拦住管理员进购买动作。
 * <p>
 * 只挂在有副作用的写接口上（建单、购物车写操作、预支付/模拟支付），
 * 读取接口不拦，管理端以后要查数据时不需要额外绕路。
 * 商家端接口走 {@code MerchantAuthInterceptor}，不在本 Guard 的范围内。
 * <p>
 * 身份只从 {@link UserContext} 取，和 {@code UserGuard} 一样每次回库查
 * {@code user.is_admin}：管理员位被撤销后，手里的旧 token 当场失去特权。
 */
@Component
@RequiredArgsConstructor
public class CustomerGuard {

    private final UserMapper userMapper;

    public void requireNotAdmin() {
        Long userId = UserContext.userId();
        User user = userId == null ? null : userMapper.selectById(userId);
        if (user != null && user.getIsAdmin() != null && user.getIsAdmin() == 1) {
            throw new BizException(ResultCode.FORBIDDEN, "管理端账号不能进行购买操作");
        }
    }
}
