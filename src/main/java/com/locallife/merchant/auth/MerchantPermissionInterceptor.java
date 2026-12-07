package com.locallife.merchant.auth;

import com.locallife.auth.MerchantContext;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;

import java.util.List;

/**
 * 商户内角色权限：店长全部放行，店员只保留核销、只读查询、菜品上下架和修改自己的密码。
 * <p>
 * 注册在 {@link MerchantAuthInterceptor} 之后，所以这里能直接读 {@link MerchantContext#role()}；
 * 登录/注册/品类下拉是公开接口，在 WebConfig 里和 Auth 拦截器一起排除。
 * <p>
 * 规则刻意做成「默认拒绝」：
 * <ul>
 *   <li>店长专属前缀（含 GET）：定向发券 coupon-tasks、店员管理 staff、结算 settlements（后续接口占位）；</li>
 *   <li>站内通知整段放行：店员也要能看通知、标记已读；</li>
 *   <li>默认 GET 放行，店长/店员都可读（经营数据、订单、售后、菜品、券等）；</li>
 *   <li>默认非 GET 只给店长，仅四条例外放给店员：核销、菜品上/下架、改自己密码、站内通知已读。</li>
 * </ul>
 * 所以门店资料/开业状态、菜品新增编辑、券新增与上下架、定向发券、店员管理这些写操作
 * 都会落到最后的兜底拒绝；以后新增的写接口如果忘了加白名单，也只会对店员关闭，不会误放行。
 */
@Component
public class MerchantPermissionInterceptor implements HandlerInterceptor {

    private static final String FORBIDDEN_MESSAGE = "当前账号无权限执行该操作";

    private static final AntPathMatcher MATCHER = new AntPathMatcher();
    private static final UrlPathHelper PATH_HELPER = UrlPathHelper.defaultInstance;

    /** 店长专属（含 GET）：定向发券、店员管理、结算账单。 */
    private static final List<String> OWNER_ONLY = List.of(
            "/api/merchant/coupon-tasks/**",
            "/api/merchant/staff/**",
            "/api/merchant/settlements/**");

    /** 站内通知：店员也要能看、能标记已读，整段前缀对店长/店员都放行。 */
    private static final String NOTIFICATIONS_PATH = "/api/merchant/notifications/**";

    /** 店员唯一允许的菜品写操作：上/下架（售罄）。 */
    private static final String PRODUCT_STATUS_PATH = "/api/merchant/products/*/status";

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        if (!(handler instanceof HandlerMethod)) return true;

        // 店长拥有全部权限；走到这里说明 Auth 拦截器已通过，MerchantContext 一定已注入
        if (MerchantContext.isOwner()) return true;

        String path = PATH_HELPER.getPathWithinApplication(req);
        String method = req.getMethod();

        if (matchesAny(path, OWNER_ONLY)) {
            throw forbidden();
        }

        // 站内通知对店长/店员都放行：列表、未读数、单条已读、全部已读
        if (MATCHER.match(NOTIFICATIONS_PATH, path)) return true;

        // 只读接口对店员开放：经营数据、订单/售后、菜品、券都靠这一条
        if ("GET".equals(method)) return true;

        // 非 GET 默认店长专属，只有下面三条例外可以给店员
        if (isStaffWritable(method, path)) return true;

        // 未知的非 GET（含后续新增的写接口）一律按店长专属处理
        throw forbidden();
    }

    /**
     * 店员被允许的三类写操作：核销、菜品上/下架、改自己的密码。
     * 通知已读在上面的整段前缀里放行，不在这里重复。
     */
    private static boolean isStaffWritable(String method, String path) {
        if ("POST".equals(method) && "/api/merchant/verify".equals(path)) return true;
        if ("PATCH".equals(method) && MATCHER.match(PRODUCT_STATUS_PATH, path)) return true;
        if ("PUT".equals(method) && "/api/merchant/auth/password".equals(path)) return true;
        return false;
    }

    private static boolean matchesAny(String path, List<String> patterns) {
        for (String pattern : patterns) {
            if (MATCHER.match(pattern, path)) return true;
        }
        return false;
    }

    private static BizException forbidden() {
        return new BizException(ResultCode.FORBIDDEN, FORBIDDEN_MESSAGE);
    }
}
