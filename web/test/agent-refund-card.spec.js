import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const router = vi.hoisted(() => ({
  push: vi.fn(),
  currentRoute: { value: { path: '/orders', fullPath: '/orders' } }
}))
vi.mock('vue-router', () => ({ useRouter: () => router }))
vi.mock('element-plus', () => ({
  ElMessage: { success: vi.fn(), error: vi.fn(), warning: vi.fn() }
}))
vi.mock('../src/api', () => ({
  api: {
    agentAction: vi.fn(),
    confirmAgentAction: vi.fn(),
    cancelAgentAction: vi.fn()
  }
}))

import AgentActionCard from '../src/components/agent/AgentActionCard.vue'
import * as agentFormat from '../src/components/agent/agentFormat.js'
import { api } from '../src/api'
import { ElMessage } from 'element-plus'

const ORDER_NO = 'ORD202611020001'
const ACTION_ID = '11111111-1111-4111-8111-111111111111'
const future = () => new Date(Date.now() + 3600000).toISOString()

function refundAction(overrides = {}) {
  const summary = {
    orderNo: ORDER_NO,
    amount: 88.5,
    reasonCode: 'PLAN_CHANGED',
    expiresAt: future(),
    ...(overrides.summary || {})
  }
  return {
    actionId: ACTION_ID,
    type: 'APPLY_REFUND',
    status: 'PENDING',
    summary,
    expiresAt: future(),
    ...overrides,
    summary
  }
}

function mountCard(action) {
  return mount(AgentActionCard, { props: { action } })
}

function buttonByText(wrapper, pattern) {
  return wrapper.findAll('button').find((button) => pattern.test(button.text()))
}

beforeEach(() => {
  vi.clearAllMocks()
  router.push.mockReset()
})

describe('agentFormat 退款展示', () => {
  it('工具运行文案和退款原因白名单按退款语义展示', () => {
    expect(agentFormat.toolRunningLabel('prepare_refund')).toContain('退款')
    const reasonText = agentFormat.refundReasonText
    expect(typeof reasonText).toBe('function')
    if (typeof reasonText !== 'function') return
    expect(reasonText('NOT_WANT')).toBe('不想要了')
    expect(reasonText('PLAN_CHANGED')).toBe('计划有变')
    expect(reasonText('WRONG_PURCHASE')).toBe('买错了')
    expect(reasonText('OTHER')).toBe('其他')
  })

  it('退款进度状态 0..5 全部有确定文案', () => {
    const statusText = agentFormat.refundStatusText
    expect(typeof statusText).toBe('function')
    if (typeof statusText !== 'function') return
    const expected = {
      0: '待退款',
      1: '已退款',
      2: '退款失败',
      3: '退款中',
      4: '需人工',
      5: '已人工处理'
    }
    for (const [status, text] of Object.entries(expected)) {
      expect(statusText(Number(status))).toBe(text)
    }
  })
})

describe('AgentActionCard 退款动作', () => {
  it('展示退款摘要与确认取消按钮，不显示下单或支付入口', () => {
    const wrapper = mountCard(refundAction())
    const text = wrapper.text()

    expect(text).toContain(ORDER_NO)
    expect(text).toContain('88.50')
    expect(text).toContain('计划有变')
    expect(text).toContain('退款')
    expect(buttonByText(wrapper, /确认退款/)).toBeDefined()
    expect(buttonByText(wrapper, /取消/)).toBeDefined()
    expect(text).not.toContain('确认下单')
    expect(text).not.toContain('订单已创建')
    expect(text).not.toContain('去支付')
    expect(text).not.toContain('应付')
  })

  it('确认退款成功只提示申请已提交，不误报到账或跳支付', async () => {
    api.confirmAgentAction.mockResolvedValue({
      actionId: ACTION_ID,
      status: 'EXECUTED',
      orderNo: ORDER_NO,
      amount: 88.5,
      refundStatus: 0
    })
    const wrapper = mountCard(refundAction())
    const confirm = buttonByText(wrapper, /确认退款/)
    expect(confirm).toBeDefined()
    if (!confirm) return

    await confirm.trigger('click')
    await flushPromises()

    expect(api.confirmAgentAction).toHaveBeenCalledWith(ACTION_ID)
    const patches = wrapper.emitted('update') || []
    const patch = patches.at(-1)?.[0] || {}
    expect(patch.status).toBe('EXECUTED')
    expect(patch.orderNo).toBe(ORDER_NO)
    expect(patch.refundStatus).toBe(0)
    expect(patch.payUrl).toBeFalsy()
    expect(ElMessage.success).toHaveBeenCalled()
    const toast = String(ElMessage.success.mock.calls.at(-1)?.[0] || '')
    expect(toast).toContain('退款')
    expect(toast).not.toMatch(/退款.*成功|成功.*退款|已退款|到账/)
    for (const call of router.push.mock.calls) {
      expect(String(call[0])).not.toMatch(/^\/pay/)
    }
  })

  it('已执行卡片按 refundStatus 展示待退款/退款中/失败等进度且禁止支付跳转', () => {
    const expected = {
      0: '待退款',
      1: '已退款',
      2: '退款失败',
      3: '退款中',
      4: '需人工',
      5: '已人工处理'
    }
    for (const [status, text] of Object.entries(expected)) {
      const wrapper = mountCard(refundAction({
        status: 'EXECUTED',
        orderNo: ORDER_NO,
        amount: 88.5,
        refundStatus: Number(status),
        payUrl: '/pay/' + ORDER_NO
      }))
      const body = wrapper.text()
      expect(body).toContain(text)
      expect(body).toContain(ORDER_NO)
      expect(body).not.toContain('订单已创建')
      expect(body).not.toContain('去支付')
      expect(body).not.toContain('到账')
      expect(wrapper.html()).not.toContain('/pay/')
      wrapper.unmount()
    }
  })

  it('取消退款动作后不再创建订单也不跳支付', async () => {
    api.cancelAgentAction.mockResolvedValue({
      actionId: ACTION_ID,
      status: 'CANCELLED'
    })
    const wrapper = mountCard(refundAction())
    const cancel = buttonByText(wrapper, /取消/)
    expect(cancel).toBeDefined()
    if (!cancel) return

    await cancel.trigger('click')
    await flushPromises()

    expect(api.cancelAgentAction).toHaveBeenCalledWith(ACTION_ID)
    const patch = (wrapper.emitted('update') || []).at(-1)?.[0] || {}
    expect(patch.status).toBe('CANCELLED')
    expect(router.push).not.toHaveBeenCalled()

    const cancelled = mountCard(refundAction({ status: 'CANCELLED' }))
    expect(cancelled.text()).toContain('取消')
    expect(cancelled.text()).not.toContain('订单已创建')
    expect(cancelled.text()).not.toContain('去支付')
  })

  it('退款异常展示未知/失败原因，不提示成功也不跳支付', async () => {
    const unknown = '退款结果未知，请到订单页查看售后进度'
    const wrapper = mountCard(refundAction({
      status: 'FAILED',
      errorMessage: unknown
    }))
    expect(wrapper.text()).toContain(unknown)
    expect(wrapper.text()).not.toContain('订单已创建')
    expect(wrapper.text()).not.toContain('去支付')

    api.confirmAgentAction.mockRejectedValue({
      status: 409,
      code: 409,
      message: unknown
    })
    api.agentAction.mockResolvedValue({
      actionId: ACTION_ID,
      status: 'FAILED',
      summary: refundAction().summary,
      errorMessage: unknown
    })
    const retry = mountCard(refundAction())
    const confirm = buttonByText(retry, /确认退款/)
    expect(confirm).toBeDefined()
    if (!confirm) return
    await confirm.trigger('click')
    await flushPromises()

    expect(retry.text()).toContain(unknown)
    expect(ElMessage.success).not.toHaveBeenCalled()
    expect(router.push).not.toHaveBeenCalled()
  })

  it('FAILED 退款卡不能重新确认或取消，避免未知结果被覆盖', async () => {
    const unknown = '退款结果未知，请到订单页查看售后进度'
    const wrapper = mountCard(refundAction({
      status: 'FAILED',
      errorMessage: unknown
    }))

    const confirm = buttonByText(wrapper, /确认退款|重新确认/)
    if (confirm) {
      expect(confirm.attributes('disabled')).toBeDefined()
      await confirm.trigger('click')
    }
    const cancel = buttonByText(wrapper, /取消/)
    if (cancel) {
      expect(cancel.attributes('disabled')).toBeDefined()
      await cancel.trigger('click')
    }
    await flushPromises()

    expect(api.confirmAgentAction).not.toHaveBeenCalled()
    expect(api.cancelAgentAction).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain(unknown)
    expect(ElMessage.success).not.toHaveBeenCalled()
  })

  it('空确认响应不能提示退款提交成功', async () => {
    api.confirmAgentAction.mockResolvedValue({})
    const wrapper = mountCard(refundAction())
    const confirm = buttonByText(wrapper, /确认退款/)
    expect(confirm).toBeDefined()
    if (!confirm) return

    await confirm.trigger('click')
    await flushPromises()

    expect(ElMessage.success).not.toHaveBeenCalled()
    expect(wrapper.text()).not.toContain('退款申请已提交')
    expect(wrapper.text()).not.toContain('已提交')
  })
})
