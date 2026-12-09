import { expect, test } from '@playwright/test'
import {
  createPaidOrder,
  customerToken,
  loginCustomer
} from './fixtures.js'

test('E2E-04 退款申请与售后进度', async ({ page, request }) => {
  await loginCustomer(page)
  const token = await customerToken(page)
  const order = await createPaidOrder(request, token)

  await page.goto('/orders')
  const orderCard = page.locator('.order-card').filter({ hasText: order.orderNo }).first()
  await expect(orderCard).toBeVisible()
  await orderCard.getByRole('button', { name: '查看详情' }).click()

  const drawer = page.locator('.el-drawer').filter({ hasText: '订单详情' })
  await expect(drawer).toBeVisible()
  await expect(drawer.locator('.drawer-summary .status-pill')).toHaveText('已支付')
  await drawer.getByRole('button', { name: '申请退款' }).click()

  const dialog = page.locator('.el-dialog:visible').filter({ hasText: '申请退款' })
  await expect(dialog).toBeVisible()
  await dialog.locator('.el-select__wrapper').click()
  await page.locator('.el-select-dropdown__item').filter({ hasText: '计划有变' }).first().click()
  await dialog.locator('textarea').fill('E2E 自动退款原因')
  await dialog.getByTestId('refund-submit').click()

  await expect(page.getByText('退款申请已提交', { exact: true }).first()).toBeVisible()
  await expect(drawer.locator('.drawer-summary .status-pill')).toHaveText('退款中')
  await expect(drawer.locator('.after-sale-reason')).toContainText('计划有变')
  await expect(drawer.locator('.after-sale-reason')).toContainText('E2E 自动退款原因')
  await expect(drawer.locator('.after-sale-timeline')).toContainText('退款申请已提交')
})
