import { describe, expect, it } from 'vitest'
import { renderMarkdown } from '../src/components/agent/markdown.js'

describe('renderMarkdown', () => {
  it('转义模型输出里的原始 HTML', () => {
    const html = renderMarkdown('<img src=x onerror=alert(1)>')

    expect(html).toContain('&lt;img')
    expect(html).not.toContain('<img')
  })

  it('拦截 javascript: 链接', () => {
    const html = renderMarkdown('[点我](javascript:alert(1))')

    expect(html).not.toMatch(/href="javascript:/i)
  })

  it('外链新窗口打开并带 noopener', () => {
    const html = renderMarkdown('[示例](https://example.com)')

    expect(html).toContain('href="https://example.com"')
    expect(html).toContain('target="_blank"')
    expect(html).toContain('rel="noopener noreferrer"')
  })

  it('站内链接不加 target', () => {
    const html = renderMarkdown('[订单](/orders)')

    expect(html).toContain('href="/orders"')
    expect(html).not.toContain('target="_blank"')
  })

  it('图片只保留 alt 文本，不加载外部图片', () => {
    const html = renderMarkdown('![猫](https://example.com/cat.png)')

    expect(html).toContain('[图片：猫]')
    expect(html).not.toContain('<img')
  })

  it('空内容返回空串', () => {
    expect(renderMarkdown(null)).toBe('')
    expect(renderMarkdown('')).toBe('')
  })
})
