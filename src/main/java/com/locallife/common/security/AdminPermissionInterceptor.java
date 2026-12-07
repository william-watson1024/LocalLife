package com.locallife.common.security;

import com.locallife.admin.entity.AdminUser;
import com.locallife.auth.AdminContext;
import com.locallife.common.api.ResultCode;
import com.locallife.common.exception.BizException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;

import java.util.List;

/**
 * 管理端角色权限（路径前缀级）。
 * <p>
 * 注册在 {@link AdminAuthInterceptor} 之后，所以这里可以直接读 {@link AdminContext#role()}；
 * 登录接口在 {@code WebConfig} 排除。规则刻意做成「默认拒绝」：
 * <ul>
 *   <li>所有角色：{@code /api/admin/auth/**}（me/password）、{@code /api/admin/dashboard}、
 *       {@code /api/admin/orders}（只读查询）；</li>
 *   <li>超级管理员（1）：全部，含 {@code /api/admin/admins}、{@code /api/admin/audit-logs}；</li>
 *   <li>运营（2）：{@code /api/admin/users}、{@code /api/admin/reviews}、
 *       {@code /api/admin/merchants}、{@code /api/admin/coupon-tasks}、
 *       {@code /api/admin/coupons}、{@code /api/admin/activities}、
 *       {@code /api/admin/announcements}、{@code /api/admin/after-sales}；</li>
 *   <li>财务（3）：{@code /api/admin/refunds}、{@code /api/admin/recon-diffs}、
 *       {@code /api/admin/settlements}；</li>
 *   <li>未知的 {@code /api/admin/**}：仅超级管理员。</li>
 * </ul>
 * 本轮不按 HTTP 方法细分：前缀放行即整个模块放行。以后新增管理接口如果忘了加白名单，
 * 只会对超级管理员开放，不会误放给运营/财务。
 */
@Component
public class AdminPermissionInterceptor implements HandlerInterceptor {

    private static final String FORBIDDEN_MESSAGE = "当前管理员无权限执行该操作";

    private static final UrlPathHelper PATH_HELPER = UrlPathHelper.defaultInstance;

    /** 所有管理端角色都放行：本人资料/改密、看板、只读订单查询。 */
    private static final List<String> COMMON_PREFIXES = List.of(
            "/api/admin/auth",
            "/api/admin/dashboard",
            "/api/admin/orders");

    /** 运营：用户、评价、商家、定向发券、平台券、平台活动与公告、售后工单。 */
    private static final List<String> OPERATOR_PREFIXES = List.of(
            "/api/admin/users",
            "/api/admin/reviews",
            "/api/admin/merchants",
            "/api/admin/coupon-tasks",
            "/api/admin/coupons",
            "/api/admin/activities",
            "/api/admin/announcements",
            "/api/admin/after-sales");

    /** 财务：退款、对账差异、结算。 */
    private static final List<String> FINANCE_PREFIXES = List.of(
            "/api/admin/refunds",
            "/api/admin/recon-diffs",
            "/api/admin/settlements");

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        if (!(handler instanceof HandlerMethod)) return true;

        // 超级管理员拥有全部权限；能走到这里说明 AdminAuthInterceptor 已注入上下文
        if (AdminContext.isSuper()) return true;

        Integer role = AdminContext.role();
        if (role == null) {
            throw forbidden();
        }

        String path = PATH_HELPER.getPathWithinApplication(req);
        if (isAllowed(role, path)) return true;

        // 未知前缀（含 /api/admin/admins、/api/admin/audit-logs）只有超级管理员能进
        throw forbidden();
    }

    /** 公共前缀所有角色都可访问，其余按角色所属模块的前缀判定。 */
    private static boolean isAllowed(Integer role, String path) {
        return matchesAny(path, COMMON_PREFIXES) || matchesAny(path, modulePrefixes(role));
    }

    /** 角色可访问的模块前缀；不认识的角色返回空列表，等价于默认拒绝。 */
    private static List<String> modulePrefixes(Integer role) {
        if (role == AdminUser.ROLE_OPERATOR) return OPERATOR_PREFIXES;
        if (role == AdminUser.ROLE_FINANCE) return FINANCE_PREFIXES;
        return List.of();
    }

    /** 路径前缀匹配：/api/admin/users 与 /api/admin/users/123 都算命中，usersX 不算。 */
    private static boolean matchesAny(String path, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (matches(path, prefix)) return true;
        }
        return false;
    }

    private static boolean matches(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    private static BizException forbidden() {
        return new BizException(ResultCode.FORBIDDEN, FORBIDDEN_MESSAGE);
    }
}
