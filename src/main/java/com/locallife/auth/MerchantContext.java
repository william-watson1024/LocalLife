package com.locallife.auth;

/**
 * 当前请求的商户身份。
 * <p>
 * 和 {@link UserContext} 分开，互不覆盖：C 端拦截器和商户拦截器各管各的路径段。
 */
public final class MerchantContext {
    private static final ThreadLocal<MerchantLogin> HOLDER = new ThreadLocal<>();

    private MerchantContext() {}

    public static void set(MerchantLogin login) { HOLDER.set(login); }
    public static MerchantLogin get() { return HOLDER.get(); }

    public static Long staffId() {
        MerchantLogin m = HOLDER.get();
        return m == null ? null : m.staffId();
    }

    public static Long merchantId() {
        MerchantLogin m = HOLDER.get();
        return m == null ? null : m.merchantId();
    }

    public static void clear() { HOLDER.remove(); }
}
