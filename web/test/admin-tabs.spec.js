import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'

// useRoute 在组件 setup 时读取当前路径；测试只需要一个可写的 path，
// 不需要装整条真实路由。用 vi.hoisted 保证 mock 工厂执行时变量已就绪。
const route = vi.hoisted(() => ({ path: '/admin/dashboard' }))
vi.mock('vue-router', () => ({ useRoute: () => route }))

import AdminTabs from '../src/components/AdminTabs.vue'
import { adminAuth } from '../src/store/adminAuth.js'

// 只替换 router-link 的渲染，保留 props / slot / attrs（data-testid、aria-current、class 都靠透传）。
const RouterLinkStub = {
  name: 'RouterLink',
  props: { to: { type: [String, Object], required: true } },
  template: '<a :href="typeof to === \'string\' ? to : to.path"><slot /></a>'
}

function mountTabs(path) {
  route.path = path
  return mount(AdminTabs, {
    global: { stubs: { RouterLink: RouterLinkStub } }
  })
}

function loginAs(role) {
  adminAuth.login({
    token: 'admin-token',
    adminId: 1,
    username: 'root',
    name: '管理员',
    role
  })
}

function groupKeys(wrapper) {
  return wrapper.findAll('.admin-group')
    .map((node) => node.attributes('data-testid').replace('admin-tab-group-', ''))
}

function groupTexts(wrapper) {
  return wrapper.findAll('.admin-group').map((node) => node.text())
}

function subKeys(wrapper) {
  return wrapper.findAll('.admin-sub .admin-tab')
    .map((node) => node.attributes('data-testid').replace('admin-tab-', ''))
}

beforeEach(() => {
  localStorage.clear()
  adminAuth.logout()
  route.path = '/admin/dashboard'
  // jsdom 没有实现 scrollIntoView；组件切换路由后会把当前子 tab 滚进视野。
  Element.prototype.scrollIntoView = vi.fn()
})

describe('AdminTabs 一级分组', () => {
  it('超级管理员（role=1）看到全部 5 个分组，看板页没有二级导航', () => {
    loginAs(1)

    const wrapper = mountTabs('/admin/dashboard')

    expect(groupKeys(wrapper)).toEqual(['home', 'trade', 'ops', 'mkt', 'sys'])
    expect(groupTexts(wrapper)).toEqual(['看板', '交易', '业务', '营销', '系统'])
    // 看板组只有 1 项，一级直达，不再重复渲染二级
    expect(wrapper.find('.admin-sub').exists()).toBe(false)
  })

  it('运营（role=2）看不到系统组，交易组收敛成单个「订单」直达入口', () => {
    loginAs(2)

    const wrapper = mountTabs('/admin/orders')

    expect(groupKeys(wrapper)).toEqual(['home', 'trade', 'ops', 'mkt'])
    expect(groupTexts(wrapper)).toEqual(['看板', '订单', '业务', '营销'])
    expect(wrapper.find('[data-testid="admin-tab-group-sys"]').exists()).toBe(false)
    // 过滤后只剩订单一项：一级就是链接本身，并标记 aria-current
    const tradeGroup = wrapper.get('[data-testid="admin-tab-group-trade"]')
    expect(tradeGroup.attributes('aria-current')).toBe('page')
    expect(wrapper.find('.admin-sub').exists()).toBe(false)
  })

  it('财务（role=3）只看得到看板与交易，业务/营销/系统组全部隐藏', () => {
    loginAs(3)

    const wrapper = mountTabs('/admin/orders')

    expect(groupKeys(wrapper)).toEqual(['home', 'trade'])
    expect(groupTexts(wrapper)).toEqual(['看板', '交易'])
    expect(wrapper.find('[data-testid="admin-tab-group-ops"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="admin-tab-group-mkt"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="admin-tab-group-sys"]').exists()).toBe(false)
  })

  it('未知角色不渲染任何分组，避免越权入口泄漏', () => {
    adminAuth.admin = { adminId: 1, username: 'x', name: 'x', role: 99 }

    const wrapper = mountTabs('/admin/dashboard')

    expect(groupKeys(wrapper)).toEqual([])
    expect(groupTexts(wrapper)).toEqual([])
    expect(wrapper.find('.admin-sub').exists()).toBe(false)
  })
})

describe('AdminTabs 二级子 tab', () => {
  it('超级管理员在订单页看到交易组 4 个子 tab，当前页高亮', () => {
    loginAs(1)

    const wrapper = mountTabs('/admin/orders')

    expect(subKeys(wrapper)).toEqual(['orders', 'refunds', 'recon-diffs', 'settlements'])
    const active = wrapper.get('[data-testid="admin-tab-orders"]')
    expect(active.classes()).toContain('active')
    expect(active.attributes('aria-current')).toBe('page')
    expect(wrapper.get('[data-testid="admin-tab-refunds"]').classes()).not.toContain('active')
  })

  it('运营在用户页只看到业务组子 tab，看不到审计日志和管理员账号', () => {
    loginAs(2)

    const wrapper = mountTabs('/admin/users')

    expect(subKeys(wrapper)).toEqual(['users', 'merchants', 'after-sales', 'reviews'])
    expect(wrapper.get('[data-testid="admin-tab-users"]').classes()).toContain('active')
    expect(wrapper.text()).not.toContain('审计日志')
    expect(wrapper.text()).not.toContain('管理员账号')
  })

  it('财务在订单页拿到退款/对账/结算，但拿不到用户和商家入口', () => {
    loginAs(3)

    const wrapper = mountTabs('/admin/orders')

    expect(subKeys(wrapper)).toEqual(['orders', 'refunds', 'recon-diffs', 'settlements'])
    expect(wrapper.get('[data-testid="admin-tab-refunds"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="admin-tab-settlements"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="admin-tab-users"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="admin-tab-merchants"]').exists()).toBe(false)
  })

  it('详情页按路径前缀仍能高亮父级分组和父级子 tab', () => {
    loginAs(1)

    const wrapper = mountTabs('/admin/merchants/1')

    expect(subKeys(wrapper)).toEqual(['users', 'merchants', 'after-sales', 'reviews'])
    expect(wrapper.get('[data-testid="admin-tab-group-ops"]').classes()).toContain('active')
    expect(wrapper.get('[data-testid="admin-tab-merchants"]').classes()).toContain('active')
  })
})
