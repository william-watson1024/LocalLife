import { beforeEach, describe, expect, it, vi } from 'vitest'

async function loadStores() {
  vi.resetModules()
  const authMod = await import('../src/store/auth.js')
  const merchantMod = await import('../src/store/merchantAuth.js')
  const adminMod = await import('../src/store/adminAuth.js')
  return {
    auth: authMod.auth,
    merchantAuth: merchantMod.merchantAuth,
    adminAuth: adminMod.adminAuth,
    normalizeAdminRole: adminMod.normalizeAdminRole,
    adminRoleText: adminMod.adminRoleText
  }
}

beforeEach(() => {
  localStorage.clear()
})

describe('adminAuth', () => {
  it('角色归一化：1/2/3 保留，其他值归 null', async () => {
    const { normalizeAdminRole, adminRoleText } = await loadStores()

    expect(normalizeAdminRole(1)).toBe(1)
    expect(normalizeAdminRole('2')).toBe(2)
    expect(normalizeAdminRole(3)).toBe(3)
    expect(normalizeAdminRole(0)).toBeNull()
    expect(normalizeAdminRole(4)).toBeNull()
    expect(normalizeAdminRole('abc')).toBeNull()
    expect(normalizeAdminRole(null)).toBeNull()
    expect(adminRoleText(1)).toBe('超级管理员')
    expect(adminRoleText(99)).toBe('管理员')
  })

  it('本地缓存损坏时按未登录处理，并清掉坏数据', async () => {
    localStorage.setItem('ll_admin_user', '{bad')

    const { adminAuth } = await loadStores()

    expect(adminAuth.admin).toBeNull()
    expect(localStorage.getItem('ll_admin_user')).toBeNull()
  })
})

describe('三端登录态隔离', () => {
  it('管理端退出不影响 C 端和商户端', async () => {
    localStorage.setItem('ll_token', 'u')
    localStorage.setItem('ll_merchant_token', 'm')
    localStorage.setItem('ll_admin_token', 'a')

    const { auth, merchantAuth, adminAuth } = await loadStores()
    adminAuth.logout()

    expect(adminAuth.token).toBe('')
    expect(auth.token).toBe('u')
    expect(merchantAuth.token).toBe('m')
  })

  it('商户退出不影响 C 端', async () => {
    localStorage.setItem('ll_token', 'u')
    localStorage.setItem('ll_merchant_token', 'm')

    const { auth, merchantAuth } = await loadStores()
    merchantAuth.logout()

    expect(merchantAuth.token).toBe('')
    expect(auth.token).toBe('u')
  })
})

describe('auth', () => {
  it('登录写缓存，改昵称同步，退出清空', async () => {
    const { auth } = await loadStores()

    auth.login({ token: 't', userId: 1, nickname: '甲', isAdmin: false })
    expect(auth.token).toBe('t')
    expect(JSON.parse(localStorage.getItem('ll_user')).nickname).toBe('甲')

    auth.updateNickname('乙')
    expect(auth.user.nickname).toBe('乙')
    expect(JSON.parse(localStorage.getItem('ll_user')).nickname).toBe('乙')

    auth.logout()
    expect(auth.token).toBe('')
    expect(auth.user).toBeNull()
    expect(localStorage.getItem('ll_user')).toBeNull()
  })

  it('C 端缓存损坏时不应白屏，按未登录处理', async () => {
    localStorage.setItem('ll_user', '{bad')

    const { auth } = await loadStores()

    expect(auth.user).toBeNull()
    expect(localStorage.getItem('ll_user')).toBeNull()
  })
})
