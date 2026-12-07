package com.locallife.common.payment;

import java.util.Set;

/**
 * 用户退款原因常量：payment 的退款申请和 order 的售后记录共用一套枚举。
 */
public final class RefundReasons {
    public static final String NOT_WANT = "NOT_WANT";
    public static final String PLAN_CHANGED = "PLAN_CHANGED";
    public static final String WRONG_PURCHASE = "WRONG_PURCHASE";
    public static final String OTHER = "OTHER";

    public static final Set<String> CODES = Set.of(NOT_WANT, PLAN_CHANGED, WRONG_PURCHASE, OTHER);
    public static final String DEFAULT = OTHER;
    public static final int MAX_TEXT = 200;

    private RefundReasons() {}
}
