package com.locallife.coupon.event;

/**
 * 用户券到账事件：{@code user_coupon} 落库后发布，通知监听器在事务提交后写站内信。
 * <p>
 * 只带快照（用户、券 id、模板 id、券名），不带实体或 Mapper：监听器可能在事务提交后执行，
 * 不能假设原实体还 attach 在会话上。普通领券/秒杀/定向发券都发布同一个事件，
 * 用户侧的通知文案和幂等规则只维护一份。
 */
public record CouponIssuedEvent(Long userId, Long userCouponId, Long templateId, String couponTitle) {}
