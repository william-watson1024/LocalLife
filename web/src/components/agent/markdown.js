import MarkdownIt from 'markdown-it'

// 模块级单例：Markdown 配置只初始化一次，不随每条消息重复创建。
// html:false 是关键：模型输出里的原始 HTML 会被转义，不会进入 v-html。
const md = new MarkdownIt({
  html: false,
  linkify: true,
  breaks: true,
  typographer: false
})

// 只放行 http(s)、mailto、站内绝对路径和锚点，挡掉 javascript:/data: 等。
md.validateLink = (url) => /^(https?:\/\/|mailto:|\/|#)/i.test(String(url || '').trim())

md.renderer.rules.link_open = (tokens, idx, options, env, self) => {
  const href = tokens[idx].attrGet('href') || ''
  if (!href.startsWith('/') && !href.startsWith('#')) {
    tokens[idx].attrSet('target', '_blank')
    tokens[idx].attrSet('rel', 'noopener noreferrer')
  }
  return self.renderToken(tokens, idx, options)
}

const escapeHtml = (value) => String(value).replace(/[&<>"']/g, (ch) => ({
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;'
}[ch]))

// 对话里不加载外部图片，避免追踪像素；只保留 alt 文本。
md.renderer.rules.image = (tokens, idx) => {
  const alt = tokens[idx].content || ''
  return `<span class="agent-md-image">[图片${alt ? '：' + escapeHtml(alt) : ''}]</span>`
}

export function renderMarkdown(content) {
  return md.render(String(content || ''))
}
