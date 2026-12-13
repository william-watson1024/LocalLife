import { expect, test } from '@playwright/test'
import {
  loginAdmin,
  loginCustomer,
  loginMerchant,
  storageValue
} from './fixtures.js'

test('E2E-01 三端会话隔离与 401 重定向', async ({ page }) => {
  await loginCustomer(page)
  await expect(page).toHaveURL(/\/merchants$/)
  const customerToken = await storageValue(page, 'll_token')
  expect(customerToken).toBeTruthy()

  await loginMerchant(page)
  await expect(page).toHaveURL(/\/merchant\/verify$/)
  const merchantToken = await storageValue(page, 'll_merchant_token')
  expect(merchantToken).toBeTruthy()
  await expect.poll(() => storageValue(page, 'll_token'), { timeout: 10_000 }).toBe(customerToken)

  // 商户登录后 C 端仍可正常访问，两个 token 并存。
  await page.goto('/merchants')
  await expect(page).toHaveURL(/\/merchants$/)
  await expect(page.locator('.nav-links')).toContainText('套餐')

  await loginAdmin(page)
  await expect(page).toHaveURL(/\/admin\/dashboard$/)
  const adminToken = await storageValue(page, 'll_admin_token')
  expect(adminToken).toBeTruthy()
  await expect.poll(() => storageValue(page, 'll_token'), { timeout: 10_000 }).toBe(customerToken)
  await expect.poll(() => storageValue(page, 'll_merchant_token'), { timeout: 10_000 }).toBe(merchantToken)

  // 管理端 token 失效：只清管理端会话并回管理端登录页，C 端与商户端不受影响。
  await page.evaluate(() => localStorage.setItem('ll_admin_token', 'invalid-e2e-admin-token'))
  await page.goto('/admin/orders')
  await expect(page).toHaveURL(/\/admin\/login$/, { timeout: 15_000 })
  await expect.poll(() => storageValue(page, 'll_admin_token'), { timeout: 10_000 }).toBeNull()
  await expect.poll(() => storageValue(page, 'll_admin_user'), { timeout: 10_000 }).toBeNull()
  expect(await storageValue(page, 'll_token')).toBe(customerToken)
  expect(await storageValue(page, 'll_merchant_token')).toBe(merchantToken)

  // 商户端 token 失效：显示商户登录表单，但 C 端 token 仍保留。
  await page.evaluate(() => localStorage.setItem('ll_merchant_token', 'invalid-e2e-merchant-token'))
  await page.goto('/merchant/verify')
  await expect(page.getByTestId('merchant-login-submit')).toBeVisible({ timeout: 15_000 })
  await expect.poll(() => storageValue(page, 'll_merchant_token'), { timeout: 10_000 }).toBeNull()
  expect(await storageValue(page, 'll_token')).toBe(customerToken)
  expect(await storageValue(page, 'll_admin_token')).toBeNull()
})
