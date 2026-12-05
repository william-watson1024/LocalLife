package com.locallife.auth;

/**
 * 当前请求的管理端身份。
 * <p>
 * 和 {@link UserContext}、{@link MerchantContext} 分开，互不覆盖：三套拦截器各管各的路径段。
 * <p>
 * {@link AdminLogin} 来自 token，只包含 adminId/username；name 与 role 由
 * {@code AdminAuthInterceptor} 每次请求回库读取后放进本上下文，因此管理员改名/调角色/禁用
 * 对已登录的 token 立即生效，不需要重新登录。
 */
public final class AdminContext {
    private static final ThreadLocal<AdminLogin> HOLDER = new ThreadLocal<>();
    private static final ThreadLocal<String> NAME = new ThreadLocal<>();
    private static final ThreadLocal<Integer> ROLE = new ThreadLocal<>();

    /** 超级管理员：拥有全部管理端权限。 */
    private static final int ROLE_SUPER = 1;

    private AdminContext() {}

    public static void set(AdminLogin login, String name, Integer role) {
        HOLDER.set(login);
        NAME.set(name);
        ROLE.set(role);
    }

    public static AdminLogin get() { return HOLDER.get(); }

    public static Long adminId() {
        AdminLogin a = HOLDER.get();
        return a == null ? null : a.adminId();
    }

    public static String username() {
        AdminLogin a = HOLDER.get();
        return a == null ? null : a.username();
    }

    /** 操作人展示名（admin_user.name），审计日志使用；未登录时为 null。 */
    public static String name() { return NAME.get(); }

    /** 当前管理员角色：1 超级管理员 / 2 运营 / 3 财务；未登录时为 null。 */
    public static Integer role() { return ROLE.get(); }

    public static boolean isSuper() {
        Integer role = ROLE.get();
        return role != null && role == ROLE_SUPER;
    }

    public static void clear() {
        HOLDER.remove();
        NAME.remove();
        ROLE.remove();
    }
}
