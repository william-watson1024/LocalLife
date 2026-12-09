import { describe, expect, it } from 'vitest'
import {
  couponUnavailableReason,
  splitCheckoutCoupons
} from '../src/composables/couponGroups.js'

const NOW = Date.parse('2026-12-09T12:00:00+08:00')
const CONTEXT = { merchantId: 5, originalAmount: 100, now: NOW }

function coupon(overrides = {}) {
  return {
    id: 1,
    status: 0,
    merchantId: null,
    merchantName: '',
    thresholdAmount: 50,
    discountAmount: 10,
    expireAt: '2030-01-01T00:00:00',
    ...overrides
  }
}

describe('couponUnavailableReason', () => {
  it('未使用、未过期、平台券、达到门槛时返回 null', () => {
    expect(couponUnavailableReason(coupon(), CONTEXT)).toBeNull()
  })

  it('按状态给出不可用原因：1 已锁定、2 已使用、3 已过期', () => {
    expect(couponUnavailableReason(coupon({ status: 1 }), CONTEXT)).toBe('已锁定')
    expect(couponUnavailableReason(coupon({ status: 2 }), CONTEXT)).toBe('已使用')
    expect(couponUnavailableReason(coupon({ status: 3 }), CONTEXT)).toBe('已过期')
  })

  it('状态仍是未使用但有效期已到（过期任务还没跑到）也算已过期', () => {
    expect(couponUnavailableReason(
      coupon({ expireAt: '2026-12-09T11:59:59+08:00' }), CONTEXT
    )).toBe('已过期')
    expect(couponUnavailableReason(
      coupon({ expireAt: '2026-12-09T12:00:00+08:00' }), CONTEXT
    )).toBe('已过期')
    expect(couponUnavailableReason(coupon({ expireAt: null }), CONTEXT)).toBe('已过期')
  })

  it('适用商家不一致时带店名，缺店名退回通用文案；同商家通过', () => {
    expect(couponUnavailableReason(
      coupon({ merchantId: 9, merchantName: '老王饭店' }), CONTEXT
    )).toBe('仅限「老王饭店」使用')
    expect(couponUnavailableReason(coupon({ merchantId: 9 }), CONTEXT)).toBe('不适用此商家')
    expect(couponUnavailableReason(coupon({ merchantId: 5 }), CONTEXT)).toBeNull()
  })

  it('门槛差额保留两位小数，刚好达到门槛可用', () => {
    expect(couponUnavailableReason(coupon({ thresholdAmount: 105 }), CONTEXT)).toBe('差 ¥5.00 可用')
    expect(couponUnavailableReason(coupon({ thresholdAmount: 100 }), CONTEXT)).toBeNull()
  })
})

describe('splitCheckoutCoupons', () => {
  it('已使用的券直接丢弃，不用和不可用券一起折叠', () => {
    const used = coupon({ id: 1, status: 2 })
    const valid = coupon({ id: 2 })

    const groups = splitCheckoutCoupons([used, valid], CONTEXT)

    expect(groups.usable.map((v) => v.coupon.id)).toEqual([2])
    expect(groups.unusable).toEqual([])
  })

  it('可用/不可用按原顺序分组，并带上对应原因', () => {
    const valid = coupon({ id: 1, status: 0 })
    const locked = coupon({ id: 2, status: 1 })
    const expired = coupon({ id: 3, status: 3 })
    const otherMerchant = coupon({ id: 4, merchantId: 9, merchantName: '老王饭店' })
    const tooExpensive = coupon({ id: 5, thresholdAmount: 150 })

    const groups = splitCheckoutCoupons(
      [valid, locked, expired, otherMerchant, tooExpensive],
      CONTEXT
    )

    expect(groups.usable.map((v) => v.coupon.id)).toEqual([1])
    expect(groups.usable[0].reason).toBeNull()
    expect(groups.unusable.map((v) => v.coupon.id)).toEqual([2, 3, 4, 5])
    expect(groups.unusable.map((v) => v.reason)).toEqual([
      '已锁定',
      '已过期',
      '仅限「老王饭店」使用',
      '差 ¥50.00 可用'
    ])
  })

  it('不改入参、不丢字段，只加 reason', () => {
    const valid = coupon({ id: 7 })
    const input = [valid]

    const groups = splitCheckoutCoupons(input, CONTEXT)

    expect(input).toEqual([valid])
    expect(groups.usable[0].coupon).toBe(valid)
  })
})
