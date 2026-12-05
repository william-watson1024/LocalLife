package com.locallife.auth;

/**
 * 管理端 token 里的身份：adminId 是 {@code admin_user.id}，username 只用于展示/日志。
 * <p>
 * 和 C 端 {@link LoginUser}、商户 {@link MerchantLogin} 完全分开，不共享自增 id 空间。
 */
public record AdminLogin(Long adminId, String username) {}
