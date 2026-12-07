package com.locallife.merchant.auth;

import com.locallife.auth.BearerTokenParser;
import com.locallife.auth.JwtUtil;
import com.locallife.auth.MerchantContext;
import com.locallife.auth.MerchantLogin;
import com.locallife.merchant.entity.MerchantStaff;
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
        // C 端 token、过期 token、伪造 token 一视同仁
        MerchantLogin login = BearerTokenParser.parse(req, "missing merchant token",
                "invalid merchant token", jwtUtil::parseMerchant);

        MerchantStaff staff = merchantGuard.check(login);
        MerchantContext.set(login, staff.getRole());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse resp, Object h, Exception ex) {
        MerchantContext.clear();
    }
}
