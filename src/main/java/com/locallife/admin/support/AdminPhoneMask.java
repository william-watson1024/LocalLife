package com.locallife.admin.support;

/**
 * 管理端展示用的手机号脱敏：保留前 3 位与后 4 位，中间固定 4 个星号。
 * <p>
 * 订单列表与订单详情都要展示同一个手机号，脱敏口径必须一致（与
 * {@code UserService}/{@code AdminUserService} 的展示口径保持一致）；
 * 空值或异常长度返回 {@code ***}，不把不完整号码暴露出去。
 */
public final class AdminPhoneMask {

    private AdminPhoneMask() {}

    /** 138****8000；空值或非 11 位号码返回 ***。 */
    public static String of(String phone) {
        if (phone == null || phone.length() != 11) {
            return "***";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
