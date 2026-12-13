package com.locallife.auth;

import com.locallife.common.security.AbuseGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

@Component
@RequiredArgsConstructor
public class AuthInterceptor implements HandlerInterceptor {

    /** 秒杀入口不再回库查用户状态；其他 C 端接口保持原行为。 */
    private static final String SECKILL_PATTERN = "/api/coupons/{templateId}/seckill";

    /** 券查询高频只读路径：同样只验 JWT，不查 user 表。 */
    private static final String COUPON_QUERY_PREFIX = "/api/coupons/";

    private final JwtUtil jwtUtil;
    private final UserGuard userGuard;
    private final AbuseGuard abuseGuard;

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        if (!(handler instanceof HandlerMethod)) return true;
        // 只捕获验签/解析异常：商户 token 在 parse 里就被拒，进不了 C 端接口
        LoginUser login = BearerTokenParser.parse(req, "missing token", "invalid token", jwtUtil::parse);

        // 使用映射后的路由和已验签身份，在用户状态查库之前限制全部下单请求。
        // 购物车下单（POST /api/orders/cart）与单菜品下单共用同一份下单配额。
        String pattern = (String) req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if ("POST".equals(req.getMethod())
                && ("/api/orders".equals(pattern) || "/api/orders/cart".equals(pattern))) {
            abuseGuard.checkOrderCreate(login.userId());
        }

        // 秒杀与券查询是高频热路径：只验 JWT，不回库查用户状态；领券等写入口保持禁用即时生效。
        // 关闭即时生效是业务取舍，见 docs/1300-决策记录/1330-秒杀幂等查询取舍.md。
        if (!SECKILL_PATTERN.equals(pattern) && !isCouponQuery(req, pattern)) {
            // 放在 try 外面：账号被禁用抛的 401 不能被当成「token 坏了」吞掉
            userGuard.check(login);
        }
        UserContext.set(login);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse resp, Object h, Exception ex) {
        UserContext.clear();
    }

    /** 券查询都是只读 GET：列表、详情、我的券、秒杀发放状态，只验 JWT 即可。 */
    private static boolean isCouponQuery(HttpServletRequest req, String pattern) {
        return "GET".equals(req.getMethod())
                && pattern != null
                && pattern.startsWith(COUPON_QUERY_PREFIX);
    }
}
