import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const route = vi.hoisted(() => ({ params: { productId: '11' }, fullPath: '/checkout/11' }))
const router = vi.hoisted(() => ({ back: vi.fn(), replace: vi.fn() }))
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => router }))
// 只用到弹提示，没必要把整个 element-plus 拉进 jsdom
vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), error: vi.fn(), warning: vi.fn() }
}))
vi.mock('../src/api', () => ({
  api: { product: vi.fn(), myCoupons: vi.fn(), createOrder: vi.fn() }
}))

import Checkout from '../src/views/Checkout.vue'
import { api } from '../src/api'
import { ElMessage } from 'element-plus'

const future = () => new Date(Date.now() + 86400000).toISOString()

const product = {
  id: 11,
  title: '双人套餐',
  description: '到店自取',
  salePrice: '50.00',
  originalPrice: '80.00',
  stock: 5,
  merchantId: 3
}

function coupon(overrides) {
  return {
    id: 1,
    title: '优惠券',
    status: 0,
    expireAt: future(),
    thresholdAmount: '0',
    discountAmount: '10',
    merchantId: null,
    ...overrides
  }
}

async function mountCheckout({ productOverride = {}, coupons = [] } = {}) {
  api.product.mockResolvedValue({ ...product, ...productOverride })
  api.myCoupons.mockResolvedValue({ records: coupons, hasMore: false })
  api.createOrder.mockResolvedValue({ orderNo: 'O1' })

  const wrapper = mount(Checkout, {
    global: { stubs: { 'el-skeleton': true } }
  })
  await flushPromises()
  return wrapper
}

function summaryLine(wrapper, index) {
  return wrapper.findAll('.ck-line')[index].text()
}

function couponButtons(wrapper) {
  // 第 0 个是「不使用优惠券」，后面按券列表顺序排列
  return wrapper.findAll('.ck-coupon')
}

beforeEach(() => {
  vi.clearAllMocks()
  route.params.productId = '11'
  router.back.mockReset()
  router.replace.mockReset()
})

describe('Checkout 优惠券可用性', () => {
  it('按状态/有效期/门槛/门店逐张判定，并把不可用原因展示成禁用态', async () => {
    const coupons = [
      coupon({ id: 1, discountAmount: '10', thresholdAmount: '40' }), // 可用
      coupon({ id: 2, status: 1, title: '锁定券' }),
      coupon({ id: 3, expireAt: '2020-01-01T00:00:00.000Z', title: '过期券' }),
      coupon({ id: 4, thresholdAmount: '120', discountAmount: '20', title: '高门槛券' }),
      coupon({ id: 5, merchantId: 9, merchantName: '另一家', title: '跨店券' })
    ]
    const wrapper = await mountCheckout({ coupons })

    expect(wrapper.get('.ck-group-count').text()).toBe('1 张')
    // 不可用券默认折叠在「不可用优惠券」分组里，展开后才渲染禁用态
    expect(couponButtons(wrapper)).toHaveLength(2)
    await wrapper.get('.ck-group-toggle').trigger('click')
    expect(couponButtons(wrapper)).toHaveLength(6)

    const reasons = wrapper.findAll('.ck-coupon-note').map((node) => node.text())
    // 可用券展示的是到期日，不可用券展示具体原因
    expect(reasons[0]).toMatch(/^至 \d{4}-\d{2}-\d{2}$/)
    expect(reasons.slice(1)).toEqual([
      '已锁定',
      '已过期',
      '差 ¥70.00 可用',
      '仅限「另一家」使用'
    ])

    const buttons = couponButtons(wrapper)
    expect(buttons[1].attributes('disabled')).toBeUndefined()
    for (const index of [2, 3, 4, 5]) {
      expect(buttons[index].attributes('disabled')).toBeDefined()
    }
  })

  it('选券后优惠和应付同步变化，优惠金额不会超过原价', async () => {
    const coupons = [
      coupon({ id: 1, discountAmount: '10', thresholdAmount: '0' }),
      coupon({ id: 2, discountAmount: '80', thresholdAmount: '0' })
    ]
    const wrapper = await mountCheckout({ coupons })

    expect(summaryLine(wrapper, 0)).toBe('原价¥50.00')
    expect(summaryLine(wrapper, 1)).toBe('优惠¥0.00')
    expect(wrapper.get('.ck-total b').text()).toBe('¥50.00')

    await couponButtons(wrapper)[1].trigger('click')
    expect(summaryLine(wrapper, 1)).toContain('−¥10.00')
    expect(wrapper.get('.ck-total b').text()).toBe('¥40.00')

    // 80 元的券抵 50 元的单：优惠封顶为原价，应付归零而不是负数
    await couponButtons(wrapper)[2].trigger('click')
    expect(summaryLine(wrapper, 1)).toContain('−¥50.00')
    expect(wrapper.get('.ck-total b').text()).toBe('¥0.00')
  })

  it('数量改小到不满足门槛时自动取消已选券', async () => {
    const coupons = [coupon({ id: 1, discountAmount: '10', thresholdAmount: '60' })]
    const wrapper = await mountCheckout({ coupons })

    await wrapper.get('[aria-label="增加数量"]').trigger('click')
    expect(wrapper.get('.ck-stepper span').text()).toBe('2')
    await couponButtons(wrapper)[1].trigger('click')
    expect(wrapper.get('.ck-total b').text()).toBe('¥90.00')

    await wrapper.get('[aria-label="减少数量"]').trigger('click')
    expect(wrapper.get('.ck-stepper span').text()).toBe('1')
    // 50 元不够 60 元门槛：选中的券被清掉，金额回到未用券状态
    expect(wrapper.get('.ck-total b').text()).toBe('¥50.00')
    expect(summaryLine(wrapper, 1)).toBe('优惠¥0.00')
    expect(couponButtons(wrapper)[0].classes()).toContain('on')
  })

  it('数量受库存上限约束，售罄时提交按钮禁用且不发请求', async () => {
    const inStock = await mountCheckout({ productOverride: { stock: 2 } })

    await inStock.get('[aria-label="增加数量"]').trigger('click')
    expect(inStock.get('.ck-stepper span').text()).toBe('2')
    expect(inStock.get('[aria-label="增加数量"]').attributes('disabled')).toBeDefined()
    expect(inStock.get('.ck-total b').text()).toBe('¥100.00')
    inStock.unmount()

    const soldOut = await mountCheckout({ productOverride: { stock: 0 } })
    const submit = soldOut.get('[data-testid="checkout-submit"]')
    expect(submit.attributes('disabled')).toBeDefined()
    expect(submit.text()).toBe('已售罄')
    expect(api.createOrder).not.toHaveBeenCalled()
  })
})

describe('Checkout 提交订单', () => {
  it('提交时带上所选券和幂等键，成功后跳转订单页', async () => {
    const coupons = [coupon({ id: 7, discountAmount: '5', thresholdAmount: '0' })]
    const wrapper = await mountCheckout({ coupons })

    await couponButtons(wrapper)[1].trigger('click')
    await wrapper.get('[data-testid="checkout-submit"]').trigger('click')
    await flushPromises()

    expect(api.createOrder).toHaveBeenCalledTimes(1)
    const payload = api.createOrder.mock.calls[0][0]
    expect(payload).toMatchObject({ productId: 11, quantity: 1, userCouponId: 7 })
    // 幂等键必须是非空字符串，重试时后端据此去重
    expect(typeof payload.requestId).toBe('string')
    expect(payload.requestId.length).toBeGreaterThan(0)

    expect(ElMessage.success).toHaveBeenCalledWith(expect.stringContaining('下单成功'))
    expect(router.replace).toHaveBeenCalledWith('/orders')
  })
})
