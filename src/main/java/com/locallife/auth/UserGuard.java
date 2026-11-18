package com.locallife.auth;

import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * C 端身份二次校验，和商户端的 {@code MerchantGuard} 对称。
 * <p>
 * token 只证明「签发时是谁」，不证明「现在还能不能用」。这里每个请求回库查一次状态：
 * 账号被禁用、被删除后，手里的旧 token 当场失效，不用等 12 小时自然过期。
 * <p>
 * 代价是每个 C 端请求多一次主键查询。走主键的单行读，和业务自己的查询比可以忽略；
 * 换来的是「禁用即时生效」这个能讲清楚的安全保证。不想要这个代价，就得接受
 * 「token 有效期内踢不掉人」，两者只能选一个。
 */
@Component
@RequiredArgsConstructor
public class UserGuard {

    private final UserMapper userMapper;

    public void check(LoginUser login) {
        if (login == null) {
            throw new BizException(ResultCode.UNAUTHORIZED, "missing token");
        }
        User user = userMapper.selectById(login.userId());
        if (user == null || user.getStatus() == null || user.getStatus() != 0) {
            // 不区分「用户不存在」和「被禁用」：两者都只需要知道「重新登录」
            throw new BizException(ResultCode.UNAUTHORIZED, "账号不可用，请重新登录");
        }
    }
}
