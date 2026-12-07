package com.locallife.common.security;

/**
 * 管理端角色编号，与 {@code admin_user.role} 的落库值一致。
 */
public final class AdminRoles {
    /** 超级管理员：拥有全部管理端权限。 */
    public static final int SUPER = 1;
    /** 运营：用户、评价、商家、定向发券、平台券、平台活动与公告、售后工单。 */
    public static final int OPERATOR = 2;
    /** 财务：退款、对账、结算。 */
    public static final int FINANCE = 3;

    private AdminRoles() {}
}
