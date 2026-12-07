package com.locallife.auth;

/**
 * C 端账号状态端口：auth 只做身份校验，不直接依赖 user 的实体和 Mapper。
 * <p>
 * 实现由 user 模块提供；这里只暴露 Guard 需要的两个状态位。
 */
public interface UserAccountPort {

    /** 返回 null 表示用户不存在。 */
    UserAccount find(Long userId);

    /** 账号状态快照：status 0 正常 / 1 禁用；isAdmin 1 表示管理员。 */
    record UserAccount(Integer status, Integer isAdmin) {}
}
