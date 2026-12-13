import { expect, test } from '@playwright/test'
import {
  TEST_DATA,
  adminApiToken,
  createE2EAdmins,
  loginAdmin,
  logoutAdmin
} from './fixtures.js'

test('E2E-05 管理端角色可见性', async ({ page, request }) => {
  // 前置：SUPER 通过管理端接口创建运营、财务两个专用账号。
  const superToken = await adminApiToken(request)
  await createE2EAdmins(request, superToken)

  await loginAdmin(page)
  await expect(page.getByTestId('admin-tab-group-sys')).toBeVisible()
  await page.getByTestId('admin-tab-group-ops').click()
  await expect(page).toHaveURL(/\/admin\/users$/)
  await expect(page.getByTestId('admin-tab-users')).toBeVisible()
  await expect(page.getByTestId('admin-tab-merchants')).toBeVisible()
  await page.getByTestId('admin-tab-group-sys').click()
  await expect(page).toHaveURL(/\/admin\/audit-logs$/)
  await expect(page.getByTestId('admin-tab-audit-logs')).toBeVisible()
  await expect(page.getByTestId('admin-tab-admins')).toBeVisible()

  await logoutAdmin(page)
  await loginAdmin(page, TEST_DATA.operator.username, TEST_DATA.operator.password)
  await expect(page.getByTestId('admin-tab-group-sys')).toHaveCount(0)
  await page.getByTestId('admin-tab-group-ops').click()
  await expect(page).toHaveURL(/\/admin\/users$/)
  await expect(page.getByTestId('admin-tab-users')).toBeVisible()
  await expect(page.getByTestId('admin-tab-merchants')).toBeVisible()
  await expect(page.getByTestId('admin-tab-reviews')).toBeVisible()
  await page.getByTestId('admin-tab-group-mkt').click()
  await expect(page).toHaveURL(/\/admin\/platform-coupons$/)
  await expect(page.getByTestId('admin-tab-platform-coupons')).toBeVisible()
  await expect(page.getByTestId('admin-tab-admins')).toHaveCount(0)
  await expect(page.getByTestId('admin-tab-audit-logs')).toHaveCount(0)
  await page.goto('/admin/admins')
  await expect(page).toHaveURL(/\/admin\/dashboard$/)

  await logoutAdmin(page)
  await loginAdmin(page, TEST_DATA.finance.username, TEST_DATA.finance.password)
  await expect(page.getByTestId('admin-tab-group-sys')).toHaveCount(0)
  await expect(page.getByTestId('admin-tab-group-ops')).toHaveCount(0)
  await expect(page.getByTestId('admin-tab-group-mkt')).toHaveCount(0)
  await page.getByTestId('admin-tab-group-trade').click()
  await expect(page).toHaveURL(/\/admin\/orders$/)
  await expect(page.getByTestId('admin-tab-orders')).toBeVisible()
  await expect(page.getByTestId('admin-tab-refunds')).toBeVisible()
  await expect(page.getByTestId('admin-tab-recon-diffs')).toBeVisible()
  await expect(page.getByTestId('admin-tab-settlements')).toBeVisible()
  await expect(page.getByTestId('admin-tab-users')).toHaveCount(0)
  await expect(page.getByTestId('admin-tab-reviews')).toHaveCount(0)
  await page.goto('/admin/users')
  await expect(page).toHaveURL(/\/admin\/dashboard$/)
})
