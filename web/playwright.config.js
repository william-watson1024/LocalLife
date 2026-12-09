import { defineConfig } from '@playwright/test'

// 浏览器级 E2E：真实 Edge + 真实前后端 + 真实 MySQL/Redis/MQ。
// 串行执行，数据由 globalSetup 里的 scripts/e2e-reset.ps1 重置。
export default defineConfig({
  testDir: './e2e',
  globalSetup: './e2e/global-setup.js',
  timeout: 60_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  workers: 1,
  retries: 0,
  reporter: [['list']],
  outputDir: '../target/playwright-results',
  // 业务顺序固定为 01 → 02 → 04 → 05 → 03；秒杀依赖异步 MQ，放最后。
  // 每个 project 只匹配一个 spec，用 dependencies 串起来，避免 Playwright
  // 默认按文件名字典序把 03 排到 04/05 前面。单独跑某条时可加 --no-deps。
  projects: [
    { name: '01-identity', testMatch: '01-identity.spec.js' },
    { name: '02-order-verify', testMatch: '02-order-verify.spec.js', dependencies: ['01-identity'] },
    { name: '04-refund', testMatch: '04-refund.spec.js', dependencies: ['02-order-verify'] },
    { name: '05-admin-rbac', testMatch: '05-admin-rbac.spec.js', dependencies: ['04-refund'] },
    { name: '03-seckill', testMatch: '03-seckill.spec.js', dependencies: ['05-admin-rbac'] }
  ],
  use: {
    baseURL: 'http://127.0.0.1:5173',
    channel: 'msedge',
    headless: true,
    viewport: { width: 1440, height: 900 },
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai',
    trace: 'retain-on-failure',
    screenshot: 'off',
    video: 'off',
    actionTimeout: 10_000,
    navigationTimeout: 20_000
  }
})
