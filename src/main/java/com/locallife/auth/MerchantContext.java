package com.locallife.auth;

/**
 * 当前请求的商户身份。
 * <p>
 * 和 {@link UserContext} 分开，互不覆盖：C 端拦截器和商户拦截器各管各的路径段。
 * <p>
 * {@link MerchantLogin} 来自 token，只包含签发时的 staffId/merchantId/phone；
 * role 不在 token 里，由 {@code MerchantGuard} 每次回库读出后一起放进本上下文，
 * 这样店长/店员角色调整对已登录账号即时生效，不用重新签发 token。
 */
public final class MerchantContext {
    private static final ThreadLocal<MerchantLogin> HOLDER = new ThreadLocal<>();
    private static final ThreadLocal<Integer> ROLE = new ThreadLocal<>();

    /**
     * 与 {@code MerchantStaff.ROLE_OWNER} 一致。
     * 常量放在 auth 包，避免 auth 反向依赖 merchant 包；改动时两边一起改。
     */
    private static final int ROLE_OWNER = 1;

    private MerchantContext() {}

    public static void set(MerchantLogin login, Integer role) {
        HOLDER.set(login);
        ROLE.set(role);
    }

    public static MerchantLogin get() { return HOLDER.get(); }

    /** 当前商户员工角色：1 店长 / 2 店员；未登录时为 null。 */
    public static Integer role() { return ROLE.get(); }

    public static boolean isOwner() {
        Integer role = ROLE.get();
        return role != null && role == ROLE_OWNER;
    }

    public static Long staffId() {
        MerchantLogin m = HOLDER.get();
        return m == null ? null : m.staffId();
    }

    public static Long merchantId() {
        MerchantLogin m = HOLDER.get();
        return m == null ? null : m.merchantId();
    }

    public static void clear() {
        HOLDER.remove();
        ROLE.remove();
    }
}
