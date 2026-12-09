/**
 * 用户券列表的展示分组。
 *
 * 产品规则：已使用的券不再出现在用户的券列表里；当前不可用的券默认折叠，
 * 只有用户展开才展示。这里只做纯计算，界面状态由调用方维护。
 */
export const COUPON_STATUS = Object.freeze({
  UNUSED: 0,
  LOCKED: 1,
  USED: 2,
  EXPIRED: 3
})

const STATUS_REASON = {
  [COUPON_STATUS.LOCKED]: '已锁定',
  [COUPON_STATUS.USED]: '已使用',
  [COUPON_STATUS.EXPIRED]: '已过期'
}

export function isUsedCoupon(coupon) {
  return Number(coupon?.status) === COUPON_STATUS.USED
}

/**
 * 结算页口径：这张券现在能不能用于本单，不能则返回原因。
 * 已使用的券由 splitCheckoutCoupons 直接丢弃，不会进入折叠区。
 */
export function couponUnavailableReason(coupon, {
  merchantId,
  originalAmount = 0,
  now = Date.now()
} = {}) {
  if (!coupon) return '优惠券不可用'
  const status = Number(coupon.status)
  if (status !== COUPON_STATUS.UNUSED) return STATUS_REASON[status] || '优惠券不可用'
  // 过期任务每分钟才扫一次，status 还是 0 但有效期已到的券也不能让用户选
  if (!coupon.expireAt || new Date(String(coupon.expireAt)).getTime() <= now) return '已过期'
  if (coupon.merchantId != null && String(coupon.merchantId) !== String(merchantId)) {
    return coupon.merchantName ? `仅限「${coupon.merchantName}」使用` : '不适用此商家'
  }
  const gap = Number(coupon.thresholdAmount) - Number(originalAmount)
  if (gap > 0) return '差 ¥' + gap.toFixed(2) + ' 可用'
  return null
}

/**
 * 结算页把券分成「本单可用」与「本单不可用」两组；已使用的券不进入任何一组。
 * 入参是接口实体，返回值只加 reason，不改原对象。
 */
export function splitCheckoutCoupons(coupons = [], context = {}) {
  const usable = []
  const unusable = []
  for (const coupon of coupons) {
    if (isUsedCoupon(coupon)) continue
    const reason = couponUnavailableReason(coupon, context)
    if (reason) unusable.push({ coupon, reason })
    else usable.push({ coupon, reason: null })
  }
  return { usable, unusable }
}
