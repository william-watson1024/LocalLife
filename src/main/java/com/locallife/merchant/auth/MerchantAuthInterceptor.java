package com.locallife.merchant.auth;

import com.locallife.auth.JwtUtil;
import com.locallife.auth.MerchantContext;
import com.locallife.auth.MerchantLogin;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
@RequiredArgsConstructor
public class MerchantAuthInterceptor implements HandlerInterceptor {

    private final JwtUtil jwtUtil;
    private final MerchantGuard merchantGuard;

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        if (!(handler instanceof HandlerMethod)) return true;
        String header = req.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new BizException(ResultCode.UNAUTHORIZED, "missing merchant token");
        }

        MerchantLogin login;
        try {
            login = jwtUtil.parseMerchant(header.substring(7).trim());
        } catch (Exception e) {
            // C 端 token、过期 token、伪造 token 一视同仁
            throw new BizException(ResultCode.UNAUTHORIZED, "invalid merchant token");
        }

        merchantGuard.check(login);
        MerchantContext.set(login);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse resp, Object h, Exception ex) {
        MerchantContext.clear();
    }
}
