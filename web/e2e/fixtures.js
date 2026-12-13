import { expect } from '@playwright/test'

export const CUSTOMER = { phone: '13900000091', password: 'admin' }
export const MERCHANT = { phone: '13800000001', password: 'merchant123' }
export const ADMIN = { username: 'admin', password: 'admin' }

export const TEST_DATA = {
  productTitle: 'E2E测试套餐',
  normalCouponTitle: 'E2E结算券',
  seckillCouponTitle: 'E2E秒杀券',
  operator: { username: 'e2e_operator', password: 'E2ePass123', name: 'E2E运营', role: 2 },
  finance: { username: 'e2e_finance', password: 'E2ePass123', name: 'E2E财务', role: 3 }
}

async function requestJson(request, method, path, { token, data, allowCodes = [] } = {}) {
  const headers = token ? { Authorization: `Bearer ${token}` } : {}
  const res = await request.fetch(path, { method, headers, data })
  let body
  try {
    body = await res.json()
  } catch {
    throw new Error(`${method} ${path} 返回非 JSON（HTTP ${res.status}）`)
  }
  if (allowCodes.includes(body?.code)) return body
  if (body?.code !== 0) {
    throw new Error(`${method} ${path} 失败：code=${body?.code} ${body?.message || ''}`)
  }
  return body.data
}

export const getJson = (request, path, token) =>
  requestJson(request, 'GET', path, { token })

export const postJson = (request, path, data, token, opts = {}) =>
  requestJson(request, 'POST', path, { token, data, ...opts })

export async function loginCustomer(page) {
  await page.goto('/login')
  const card = page.locator('.auth-card')
  await card.getByPlaceholder('手机号').fill(CUSTOMER.phone)
  await card.getByPlaceholder('至少 6 位').fill(CUSTOMER.password)
  await page.getByTestId('login-submit').click()
  await page.waitForURL((url) => url.pathname === '/merchants', { timeout: 15_000 })
  await expect(page.locator('.nav-user-name')).toBeVisible()
}

export async function loginMerchant(page) {
  await page.goto('/merchant/verify')
  await expect(page.getByTestId('merchant-login-submit')).toBeVisible()
  await page.getByPlaceholder('商户账号手机号').fill(MERCHANT.phone)
  await page.getByPlaceholder('密码', { exact: true }).fill(MERCHANT.password)
  await page.getByTestId('merchant-login-submit').click()
  await expect(page.getByRole('heading', { name: '核销到店券' })).toBeVisible()
}

export async function loginAdmin(page, username = ADMIN.username, password = ADMIN.password) {
  await page.goto('/admin/login')
  const card = page.locator('.auth-card')
  await card.locator('input').first().fill(username)
  await card.locator('input[type=password]').fill(password)
  await page.getByTestId('admin-login-submit').click()
  await page.waitForURL((url) => url.pathname === '/admin/dashboard', { timeout: 15_000 })
}

export async function logoutAdmin(page) {
  await page.getByRole('button', { name: '退出' }).click()
  await page.waitForURL((url) => url.pathname === '/admin/login', { timeout: 10_000 })
}

export async function storageValue(page, key) {
  return page.evaluate((k) => localStorage.getItem(k), key)
}

export async function customerToken(page) {
  const token = await storageValue(page, 'll_token')
  if (!token) throw new Error('C 端 token 不存在')
  return token
}

export async function merchantApiToken(request) {
  const data = await postJson(request, '/api/merchant/auth/login', {
    phone: MERCHANT.phone,
    password: MERCHANT.password
  })
  return data.token
}

export async function adminApiToken(request) {
  const data = await postJson(request, '/api/admin/auth/login', {
    username: ADMIN.username,
    password: ADMIN.password
  })
  return data.token
}

export async function createNormalCoupon(request, token) {
  return postJson(request, '/api/merchant/coupons', {
    title: TEST_DATA.normalCouponTitle,
    thresholdAmount: 1,
    discountAmount: 0.5,
    totalCount: 10,
    perUserLimit: 1,
    validDays: 7,
    saleMode: 1
  }, token)
}

export async function receiveCoupon(request, token, templateId) {
  return postJson(request, `/api/coupons/${templateId}/receive`, undefined, token)
}

export function localDateTime(offsetMs = 0) {
  const d = new Date(Date.now() + offsetMs)
  const pad = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
    + `T${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

export async function createSeckillCoupon(request, token) {
  return postJson(request, '/api/merchant/coupons', {
    title: TEST_DATA.seckillCouponTitle,
    thresholdAmount: 1,
    discountAmount: 0.1,
    totalCount: 5,
    perUserLimit: 1,
    validDays: 1,
    saleMode: 2,
    startAt: localDateTime(10_000),
    endAt: localDateTime(60 * 60 * 1000)
  }, token)
}

export async function createE2EAdmins(request, token) {
  for (const account of [TEST_DATA.operator, TEST_DATA.finance]) {
    await postJson(request, '/api/admin/admins', {
      username: account.username,
      password: account.password,
      name: account.name,
      role: account.role
    }, token, { allowCodes: [1000] })
  }
}

export async function findTestProduct(request, token) {
  const query = encodeURIComponent(TEST_DATA.productTitle)
  const page = await getJson(request, `/api/products?keyword=${query}&page=1&size=20`, token)
  const product = page.records.find((p) => p.title === TEST_DATA.productTitle)
  if (!product) throw new Error(`未找到测试套餐：${TEST_DATA.productTitle}`)
  return product
}

export async function createPaidOrder(request, token) {
  const product = await findTestProduct(request, token)
  const order = await postJson(request, '/api/orders', {
    productId: product.id,
    quantity: 1,
    requestId: crypto.randomUUID()
  }, token)
  const paid = await postJson(request, `/api/payments/${order.orderNo}/mock-confirm`, {}, token)
  if (!paid?.paid) throw new Error(`测试订单支付失败：${order.orderNo}`)
  return order
}

export function voucherCodeInput(page) {
  return page.locator('[data-testid="verify-code-input"] input, input[data-testid="verify-code-input"]').first()
}
