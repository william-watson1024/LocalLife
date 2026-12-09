import { expect, test } from '@playwright/test'
import {
  TEST_DATA,
  createSeckillCoupon,
  loginCustomer,
  merchantApiToken
} from './fixtures.js'

test('E2E-03 秒杀券异步领取', async ({ page, request }) => {
  await loginCustomer(page)
  const merchantToken = await merchantApiToken(request)
  const coupon = await createSeckillCoupon(request, merchantToken)

  await page.goto('/coupons')
  await expect(page.getByRole('heading', { name: '限时秒杀' })).toBeVisible()
  const ticket = page.locator('.c-ticket').filter({ hasText: TEST_DATA.seckillCouponTitle }).first()
  await expect(ticket).toBeVisible()
  await expect(ticket.locator('.c-countdown')).toContainText(/距(开始|结束)/)
  await ticket.getByRole('link', { name: '查看活动' }).click()
  await page.waitForURL((url) => url.pathname === `/coupons/${coupon.id}`)
  await expect(page.locator('.d-money-cd')).toContainText(/距(开始|结束)/)

  const claim = page.locator('.d-claim')
  await expect(claim).toHaveText('立即抢券', { timeout: 15_000 })

  // 延迟一下抢券请求，让「正在确认…」这个领取中状态可以被稳定观察到；
  // 响应内容不改，后续仍然断言真实的异步结果。
  const holdSeckill = async (route) => {
    await new Promise((resolve) => setTimeout(resolve, 1500))
    await route.continue()
  }
  await page.route('**/api/coupons/*/seckill', holdSeckill)
  await claim.click()
  await expect(claim).toHaveText('正在确认…')

  await expect(page.getByText('已抢到，可在「我的券」查看')).toBeVisible({ timeout: 15_000 })
  await page.goto('/coupons')
  await expect(page.locator('#my-coupons')).toContainText(TEST_DATA.seckillCouponTitle)
})
