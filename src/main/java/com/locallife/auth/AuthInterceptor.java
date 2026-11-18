package com.locallife.auth;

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
public class AuthInterceptor implements HandlerInterceptor {

    private final JwtUtil jwtUtil;
    private final UserGuard userGuard;

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        if (!(handler instanceof HandlerMethod)) return true;
        String header = req.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new BizException(ResultCode.UNAUTHORIZED, "missing token");
        }

        LoginUser login;
        try {
            // 只捕获验签/解析异常：商户 token 在 parse 里就被拒，进不了 C 端接口
            login = jwtUtil.parse(header.substring(7).trim());
        } catch (Exception e) {
            throw new BizException(ResultCode.UNAUTHORIZED, "invalid token");
        }

        // 放在 try 外面：账号被禁用抛的 401 不能被当成「token 坏了」吞掉
        userGuard.check(login);
        UserContext.set(login);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse resp, Object h, Exception ex) {
        UserContext.clear();
    }
}