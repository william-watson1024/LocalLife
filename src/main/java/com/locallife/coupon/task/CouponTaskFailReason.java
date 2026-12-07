package com.locallife.coupon.task;

/**
 * 失败明细的行级原因：落库的 {@code reason_code} 与给运营看的中文说明成对出现。
 * <p>
 * 写失败明细的路径（V2 批量写券回退单条、读取阶段扣库存、分发阶段资格判定）共用这组原因，
 * 避免同一个原因在多处各写一份 code/文案，改文案时漏改一边。
 */
enum CouponTaskFailReason {

    /** 单条入库抛非重复键异常。 */
    INSERT_FAILED(CouponTaskFail.SYSTEM_ERROR, "入库失败"),
    /** 读取阶段 Redis 库存已经发完。 */
    SOLD_OUT(CouponTaskFail.SOLD_OUT, "优惠券已发完"),
    /** 分发阶段按 userId 查不到用户。 */
    USER_NOT_FOUND(CouponTaskFail.USER_NOT_FOUND, "用户不存在"),
    /** 分发阶段用户已禁用/注销。 */
    USER_DISABLED(CouponTaskFail.USER_DISABLED, "账号不可用"),
    /** 分发阶段用户在本券下已达领取上限。 */
    LIMIT_REACHED(CouponTaskFail.LIMIT_REACHED, "已达领取上限");

    private final String code;
    private final String reason;

    CouponTaskFailReason(String code, String reason) {
        this.code = code;
        this.reason = reason;
    }

    String code() {
        return code;
    }

    String reason() {
        return reason;
    }
}
