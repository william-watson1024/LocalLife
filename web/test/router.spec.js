import { beforeEach, describe, expect, it, vi } from 'vitest'

// 路由单测只关心守卫判定，不需要真的把页面组件（及其 element-plus 依赖）加载进来：
// 把所有被导航到的页面换成空组件，既跑得动真实路由表，又不会拖慢/污染断言。
vi.mock('../src/views/Login.vue', () => ({ default: { name: 'LoginView', template: '<div />' } }))
vi.mock('../src/views/Orders.vue', () => ({ default: { name: 'OrdersView', template: '<div />' } }))
vi.mock('../src/views/AdminDashboard.vue', () => ({ default: { name: 'AdminDashboardView', template: '<div />' } }))
vi.mock('../src/views/AdminAdmins.vue', () => ({ default: { name: 'AdminAdminsView', template: '<div />' } }))
vi.mock('../src/views/AdminLogin.vue', () => ({ default: { name: 'AdminLoginView', template: '<div />' } }))
vi.mock('../src/views/MerchantSettlements.vue', () => ({ default: { name: 'MerchantSettlementsView', template: '<div />' } }))
vi.mock('../src/views/MerchantProfile.vue', () => ({ default: { name: 'MerchantProfileView', template: '<div />' } }))
vi.mock('../src/views/MerchantVerify.vue', () => ({ default: { name: 'MerchantVerifyView', template: '<div />' } }))

// 三端登录态使用三个互不相干的 localStorage key，测试里全部显式清理，
// 避免上一条用例的缓存把下一条的“未登录”场景污染成已登录。
const C_TOKEN = 'll_token'
const C_USER = 'll_user'
const MERCHANT_TOKEN = 'll_merchant_token'
const MERCHANT_USER = 'll_merchant_user'
const ADMIN_TOKEN = 'll_admin_token'
const ADMIN_USER = 'll_admin_user'

function seedAdmin(role) {
  localStorage.setItem(ADMIN_TOKEN, 'admin-token')
  localStorage.setItem(ADMIN_USER, JSON.stringify({
    adminId: 1,
    username: 'root',
    name: '超级管理员',
    role
  }))
}

function seedMerchant(role) {
  localStorage.setItem(MERCHANT_TOKEN, 'merchant-token')
  localStorage.setItem(MERCHANT_USER, JSON.stringify({
    staffId: 9,
    merchantId: 3,
    merchantName: '测试面馆',
    name: '店员',
    role
  }))
}

function seedUser() {
  localStorage.setItem(C_TOKEN, 'user-token')
  localStorage.setItem(C_USER, JSON.stringify({ userId: 7, nickname: '甲', isAdmin: false }))
}

/**
 * 守卫在模块加载时读取一次 store，所以每条用例都重置模块缓存重新 import，
 * 让 localStorage 里的登录态真正参与判定（而不是复用上一条的 reactive 单例）。
 * 导航后再断言最终路由，重定向链条已经跑完。
 */
async function open(path) {
  vi.resetModules()
  window.history.replaceState({}, '', '/')
  const { default: router } = await import('../src/router/index.js')
  await router.push(path)
  await router.isReady()
  return router.currentRoute.value
}

beforeEach(() => {
  localStorage.clear()
  // jsdom 没有实现滚动；vue-router 的 scrollBehavior 每次导航后都会调用它。
  window.scrollTo = vi.fn()
})

describe('C 端登录闸门', () => {
  it('未登录访问订单页跳到登录页，并保留完整回跳地址', async () => {
    const route = await open('/orders?page=2')

    expect(route.path).toBe('/login')
    expect(route.query.redirect).toBe('/orders?page=2')
  })

  it('未登录可以进公开的登录页', async () => {
    const route = await open('/login')

    expect(route.path).toBe('/login')
    expect(route.meta.public).toBe(true)
    expect(route.query.redirect).toBeUndefined()
  })

  it('C 端已登录可以进订单页', async () => {
    seedUser()

    const route = await open('/orders')

    expect(route.path).toBe('/orders')
    expect(route.meta.public).toBeUndefined()
  })
})

describe('管理端闸门', () => {
  it('管理员 token + 资料齐全时可以进看板，标题标记管理端', async () => {
    seedAdmin(1)

    const route = await open('/admin/dashboard')

    expect(route.path).toBe('/admin/dashboard')
    expect(route.meta.admin).toBe(true)
    expect(document.title).toContain('管理端')
  })

  it('运营（role=2）直接输 URL 访问超管专属页会被送回看板', async () => {
    seedAdmin(2)

    const route = await open('/admin/admins')

    expect(route.path).toBe('/admin/dashboard')
    expect(route.query.redirect).toBeUndefined()
  })

  it('管理员已登录再访问管理端登录页直接进看板', async () => {
    seedAdmin(1)

    const route = await open('/admin/login')

    expect(route.path).toBe('/admin/dashboard')
  })

  it('管理员已登录访问 C 端页面会被送回管理台，而不是落进 C 端登录页', async () => {
    seedAdmin(1)

    const route = await open('/orders')

    expect(route.path).toBe('/admin/dashboard')
  })

  it('没有管理员资料时只有 token 不算登录，回到管理端登录页', async () => {
    localStorage.setItem(ADMIN_TOKEN, 'half-login-token')

    const route = await open('/admin/dashboard')

    expect(route.path).toBe('/admin/login')
  })

  it('非法管理员角色（role=4）按未登录处理，不能进管理台', async () => {
    seedAdmin(4)

    const route = await open('/admin/dashboard')

    expect(route.path).toBe('/admin/login')
  })

  it('未登录直接访问管理端业务页只跳管理端登录页，不影响 C 端路由', async () => {
    const route = await open('/admin/orders')

    expect(route.path).toBe('/admin/login')
  })
})

describe('商户端店长权限', () => {
  it('店员（role=2）访问店长专属页面退回核销台', async () => {
    seedMerchant(2)

    const route = await open('/merchant/settlements')

    expect(route.path).toBe('/merchant/verify')
  })

  it('店长（role=1）可以进店长专属页面', async () => {
    seedMerchant(1)

    const route = await open('/merchant/profile')

    expect(route.path).toBe('/merchant/profile')
  })
})
