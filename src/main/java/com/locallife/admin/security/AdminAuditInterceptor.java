package com.locallife.admin.security;

import com.locallife.admin.service.AdminAuditLogService;
import com.locallife.admin.service.AuditLogEntry;
import com.locallife.common.security.AdminContext;
import com.locallife.common.security.AuditAttributes;
import com.locallife.common.web.ClientIpResolver;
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
 * 管理端登录在 {@code AdminWebConfig} 里排除（登录没有身份，也有密码不能记）。
 * <p>
 * <b>身份</b>：必须在 {@code preHandle} 里取。{@code AdminAuthInterceptor} 会在
 * {@code afterCompletion} 清掉 {@code AdminContext}，而且拦截器的 afterCompletion 按注册顺序
 * 倒着执行，等到这里再读上下文已经拿不到人。因此 preHandle 取一次 adminId/name 放进 request
 * attribute，afterCompletion 只读写好的副本；不再回查 {@code user} 表。
 * <p>
 * <b>成功判定</b>：{@code success = ex == null && HTTP 状态 < 400 && 业务码为 0/不存在}。
 * 业务异常被 {@code GlobalExceptionHandler} 转成 HTTP 200 + 响应体 code，单看状态码会把
 * 「AdminGuard 403」「参数校验失败」「BIZ_ERROR」都误记成成功；现在由异常处理器写入
 * {@link AuditAttributes#BIZ_CODE}，这里按业务码判定失败，错误信息优先取业务异常 message。
 * <p>
 * <b>其它</b>：不记录请求体（可能含密码/隐私）；query 截断 1000；写库失败只打日志，
 * 绝不影响已经完成的业务请求。拦截器自身排在权限拦截器之前，因此「角色无权限」的写请求
 * 也会留下一条 success=0 的记录；未通过身份校验的请求没有 adminId，不写日志。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminAuditInterceptor implements HandlerInterceptor {

    private static final String ATTR_ADMIN_ID = AdminAuditInterceptor.class.getName() + ".adminId";
    private static final String ATTR_ADMIN_NAME = AdminAuditInterceptor.class.getName() + ".adminName";
    /** 需要审计的写方法；GET/HEAD/OPTIONS 一律不记 */
    private static final Set<String> AUDITED_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final AdminAuditLogService auditLogService;
    private final ClientIpResolver clientIpResolver;

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) {
        if (!shouldAudit(req, handler)) {
            return true;
        }
        // AdminAuthInterceptor 已按注册顺序先执行并写入 AdminContext；这里取好身份供 afterCompletion 使用
        Long adminId = AdminContext.adminId();
        if (adminId == null) {
            return true;
        }
        String adminName = StringUtils.hasText(AdminContext.name())
                ? AdminContext.name()
                : AdminContext.username();
        req.setAttribute(ATTR_ADMIN_ID, adminId);
        req.setAttribute(ATTR_ADMIN_NAME, adminName);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse resp,
                                Object handler, Exception ex) {
        Object attribute = req.getAttribute(ATTR_ADMIN_ID);
        if (!(attribute instanceof Long adminId)) {
            // 不是审计目标（读请求/登录），或身份校验没通过、没有可记录的操作人
            return;
        }
        try {
            int status = resp.getStatus();
            // 业务异常被 GlobalExceptionHandler 吞成 HTTP 200，只能靠 request attribute 识别
            Integer bizCode = bizCode(req);
            String bizMessage = (String) req.getAttribute(AuditAttributes.ERROR_MESSAGE);
            boolean success = ex == null && status < 400 && (bizCode == null || bizCode == 0);
            auditLogService.record(new AuditLogEntry(
                    adminId,
                    (String) req.getAttribute(ATTR_ADMIN_NAME),
                    req.getMethod(),
                    req.getRequestURI(),
                    req.getQueryString(),
                    status,
                    success,
                    errorMessage(ex, bizMessage, success, status),
                    clientIpResolver.resolve(req)));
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

    private static Integer bizCode(HttpServletRequest req) {
        Object value = req.getAttribute(AuditAttributes.BIZ_CODE);
        return value instanceof Number number ? number.intValue() : null;
    }

    /**
     * 错误信息优先级：业务异常 message（含 AdminGuard 403、参数校验）> afterCompletion 的异常
     * message > HTTP 状态兜底。成功请求不写 error_message。
     */
    private static String errorMessage(Exception ex, String bizMessage,
                                       boolean success, int status) {
        if (StringUtils.hasText(bizMessage)) {
            return bizMessage;
        }
        if (ex != null) {
            String message = ex.getMessage();
            return StringUtils.hasText(message) ? message : ex.getClass().getSimpleName();
        }
        return success ? null : "HTTP " + status;
    }
}
