package com.locallife.auth;

public final class UserContext {
    private static final ThreadLocal<LoginUser> HOLDER = new ThreadLocal<>();

    private UserContext() {}

    public static void set(LoginUser user) { HOLDER.set(user); }
    public static LoginUser get() { return HOLDER.get(); }
    public static Long userId() {
        LoginUser u = HOLDER.get();
        return u == null ? null : u.userId();
    }
    public static void clear() { HOLDER.remove(); }
}