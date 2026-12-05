package com.locallife.common.security;

import com.locallife.admin.service.AdminAuditLogService;
import com.locallife.auth.UserContext;
import com.locallife.common.web.ClientIpResolver;
import com.locallife.user.entity.User;
import com.locallife.user.mapper.UserMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Set;

/**
 * 管理端操作审计拦截器：把 {@code /api/admin/**} 的写操作落进 {@code admin_operation_log}。
 * <p>
 * <b>范围</b>：只审计写方法（POST/PUT/PATCH/DELETE），GET/HEAD/OPTIONS 都是读操作不记；
 * 管理端登录在 {@code WebConfig} 里排除（登录没有身份，也有密码不能记）。
 * <p>
 * <b>身份</b>：必须在 {@code preHandle} 里取。{@code AuthInterceptor} 在 {@code afterCompletion}
 * 会清掉 {@code UserContext}，而且两个拦截器的 afterCompletion 是按注册顺序倒着执行的，
 * 等到这里再读上下文已经拿不到人。因此 preHandle 查一次 {@link UserMapper}，把
 * adminId/adminName 放进 request attribute，afterCompletion 只读写好的副本。
 * <p>
 * <b>判定</b>：{@code success = (ex == null && HTTP 状态 < 400)}。注意本项目业务异常由
 * {@code GlobalExceptionHandler} 统一转成 HTTP 200 + 响应体 code，这类「业务失败」不会体现为
 * 失败行——审计只对「请求本身失败」（未捕获异常 / 容器错误）留 failed 记录。
 * <p>
 * <b>其它</b>：不记录请求体（可能含密码/隐私）；query 截断 1000；写库失败只打日志，
 * 绝不影响已经完成的业务请求。非管理员（会被 {@code AdminGuard} 403）不写日志，
 * 避免审计表里的 {@code admin_id} 混入普通用户。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminAuditInterceptor implements HandlerInterceptor {

    private static final String ATTR_ADMIN_ID = AdminAuditInterceptor.class.getName() + ".adminId";
    private static final String ATTR_ADMIN_NAME = AdminAuditInterceptor.class.getName() + ".adminName";
    /** 需要审计的写方法；GET/HEAD/OPTIONS 一律不记 */
    private static final Set<String> AUDITED_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final UserMapper userMapper;
    private final AdminAuditLogService auditLogService;
    private final ClientIpResolver clientIpResolver;

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        if (!shouldAudit(req, handler)) {
            return true;
        }
        // AuthInterceptor 已按注册顺序先执行并写入 UserContext；这里取好身份供 afterCompletion 使用
        Long adminId = UserContext.userId();
        User admin = adminId == null ? null : userMapper.selectById(adminId);
        if (admin == null || admin.getIsAdmin() == null || admin.getIsAdmin() != 1) {
            // 非管理员随后会被 Controller 里的 AdminGuard 拒绝，这里不写日志：审计只记管理员操作
            return true;
        }
        req.setAttribute(ATTR_ADMIN_ID, adminId);
        req.setAttribute(ATTR_ADMIN_NAME, adminName(admin));
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse resp,
                                Object handler, Exception ex) {
        Object attribute = req.getAttribute(ATTR_ADMIN_ID);
        if (!(attribute instanceof Long adminId)) {
            // 不是审计目标（读请求/登录），或 preHandle 没拿到管理员身份
            return;
        }
        try {
            int status = resp.getStatus();
            auditLogService.record(
                    adminId,
                    (String) req.getAttribute(ATTR_ADMIN_NAME),
                    req.getMethod(),
                    req.getRequestURI(),
                    req.getQueryString(),
                    status,
                    ex == null && status < 400,
                    errorMessage(ex),
                    clientIpResolver.resolve(req));
        } catch (RuntimeException e) {
            // 审计是旁路：写失败只记日志，不能把已经完成的业务请求变成失败
            log.warn("[审计] 管理端操作日志写入失败 adminId={} method={} path={}",
                    adminId, req.getMethod(), req.getRequestURI(), e);
        }
    }

    /** 只审计管理端写操作；静态资源/错误页没有 HandlerMethod，直接跳过。 */
    private static boolean shouldAudit(HttpServletRequest req, Object handler) {
        return handler instanceof HandlerMethod && AUDITED_METHODS.contains(req.getMethod());
    }

    private static String errorMessage(Exception ex) {
        if (ex == null) {
            return null;
        }
        String message = ex.getMessage();
        return StringUtils.hasText(message) ? message : ex.getClass().getSimpleName();
    }

    /** 操作人展示名：昵称优先，其次脱敏手机号；长度由 Service 按列宽截断。 */
    private static String adminName(User admin) {
        if (StringUtils.hasText(admin.getNickname())) {
            return admin.getNickname();
        }
        return maskPhone(admin.getPhone());
    }

    /** 手机号脱敏：138****8000；空值/异常长度返回 ***（与 AdminUserService / AdminOrderService 一致）。 */
    private static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return "***";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
