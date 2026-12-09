import { expect, test } from '@playwright/test'
import {
  TEST_DATA,
  createNormalCoupon,
  customerToken,
  loginCustomer,
  loginMerchant,
  merchantApiToken,
  receiveCoupon,
  voucherCodeInput
} from './fixtures.js'

test('E2E-02 下单 → 支付 → 券码 → 商家核销（含结算用券）', async ({ page, request }) => {
  await loginCustomer(page)
  const token = await customerToken(page)

  // 专用的正常券：门槛 1 元、优惠 0.5 元，用它覆盖结算页的选券与优惠金额。
  const merchantToken = await merchantApiToken(request)
  const coupon = await createNormalCoupon(request, merchantToken)
  await receiveCoupon(request, token, coupon.id)

  await page.goto('/products')
  const productCard = page.locator('.p-item').filter({ hasText: TEST_DATA.productTitle }).first()
  await expect(productCard).toBeVisible()
  await productCard.getByTestId('product-buy').click()
  await page.waitForURL(/\/checkout\/\d+$/)

  const couponButton = page.locator('.ck-coupon').filter({ hasText: TEST_DATA.normalCouponTitle })
  await expect(couponButton).toBeEnabled()
  await couponButton.click()
  await expect(page.locator('.ck-total')).toContainText('¥0.50')

  await page.getByTestId('checkout-submit').click()
  await page.waitForURL((url) => url.pathname === '/orders')

  const orderCard = page.locator('.order-card').filter({ hasText: TEST_DATA.productTitle }).first()
  await expect(orderCard).toBeVisible()
  const orderNo = (await orderCard.locator('.oc-no').innerText()).trim()
  expect(orderNo).toBeTruthy()

  await orderCard.getByRole('button', { name: '去支付' }).click()
  await page.waitForURL((url) => url.pathname === `/pay/${orderNo}`)
  await page.getByTestId('pay-confirm').click()
  await expect(page.locator('.pay-badge')).toHaveText('支付成功')

  const codeElement = page.getByTestId('voucher-code')
  await expect(codeElement).toBeVisible()
  const voucherCode = (await codeElement.innerText()).replace(/\s+/g, '')
  expect(voucherCode).toMatch(/^\d{8}$/)
  await expect(page.locator('.voucher-amount')).toContainText('0.50')

  await loginMerchant(page)
  await voucherCodeInput(page).fill(voucherCode)
  await page.getByRole('button', { name: '查询', exact: true }).click()
  const verifyCard = page.locator('.mv-card')
  await expect(verifyCard).toContainText(TEST_DATA.productTitle)
  await expect(verifyCard).toContainText('¥0.50')
  await page.getByTestId('verify-confirm').click()
  await expect(page.getByText('核销成功', { exact: true })).toBeVisible()
  await expect(page.locator('.mv-done')).toContainText('该券已核销')

  await page.goto('/orders')
  const usedCard = page.locator('.order-card').filter({ hasText: orderNo }).first()
  await expect(usedCard).toContainText('已核销')
  await usedCard.getByRole('button', { name: '查看详情' }).click()

  const drawer = page.locator('.el-drawer').filter({ hasText: '订单详情' })
  await expect(drawer).toBeVisible()
  await expect(drawer.locator('.status-pill').first()).toHaveText('已核销')
  await expect(drawer.locator('.voucher-status')).toHaveText('已核销')
  await expect(drawer.locator('.voucher-verified-at')).toContainText('核销时间')
})
