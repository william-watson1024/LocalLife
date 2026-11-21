<script setup>
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import MarkdownIt from 'markdown-it'

const props = defineProps({
  content: { type: String, default: '' }
})

const router = useRouter()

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

const rendered = computed(() => md.render(props.content || ''))

function onClick(e) {
  const link = e.target?.closest?.('a')
  if (!link) return
  const href = link.getAttribute('href') || ''
  // 站内链接走 SPA 路由；// 开头的是外部协议相对链接，不拦。
  if (href.startsWith('/') && !href.startsWith('//')) {
    e.preventDefault()
    router.push(href)
  }
}
</script>

<template>
  <div class="agent-markdown" v-html="rendered" @click="onClick"></div>
</template>

<style scoped>
.agent-markdown {
  color: var(--text-1);
  font-size: 13.5px;
  line-height: 1.75;
  word-break: break-word;
}
.agent-markdown :deep(> :first-child) { margin-top: 0; }
.agent-markdown :deep(> :last-child) { margin-bottom: 0; }

.agent-markdown :deep(p) { margin: 0 0 9px; }
.agent-markdown :deep(h1),
.agent-markdown :deep(h2),
.agent-markdown :deep(h3),
.agent-markdown :deep(h4) {
  margin: 12px 0 6px;
  font-family: var(--font-serif);
  font-weight: 600;
  line-height: 1.45;
  letter-spacing: .02em;
}
.agent-markdown :deep(h1) { font-size: 18px; }
.agent-markdown :deep(h2) { font-size: 16px; }
.agent-markdown :deep(h3),
.agent-markdown :deep(h4) { font-size: 14.5px; }

.agent-markdown :deep(ul),
.agent-markdown :deep(ol) {
  margin: 4px 0 9px;
  padding-left: 20px;
}
.agent-markdown :deep(li) { margin: 2px 0; }
.agent-markdown :deep(li > p) { margin: 0; }

.agent-markdown :deep(strong) { color: var(--text-1); font-weight: 600; }
.agent-markdown :deep(em) { color: var(--text-2); }
.agent-markdown :deep(a) {
  color: var(--gold-3);
  text-decoration: none;
  border-bottom: 1px solid rgba(217, 182, 78, .30);
  transition: color .18s ease, border-color .18s ease;
}
.agent-markdown :deep(a:hover) {
  color: var(--gold-4);
  border-bottom-color: var(--gold-4);
}

.agent-markdown :deep(code) {
  padding: 1px 5px;
  border: 1px solid rgba(255, 255, 255, .07);
  border-radius: 5px;
  background: rgba(255, 255, 255, .05);
  color: var(--gold-4);
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 12px;
}
.agent-markdown :deep(pre) {
  margin: 8px 0;
  padding: 9px 10px;
  overflow-x: auto;
  border: 1px solid var(--line);
  border-radius: 9px;
  background: rgba(0, 0, 0, .28);
}
.agent-markdown :deep(pre code) {
  padding: 0;
  border: none;
  background: none;
  color: var(--text-1);
  font-size: 11.5px;
  line-height: 1.65;
}

.agent-markdown :deep(blockquote) {
  margin: 8px 0;
  padding: 2px 0 2px 10px;
  border-left: 2px solid var(--line-2);
  color: var(--text-2);
}
.agent-markdown :deep(blockquote p) { margin: 0; }

.agent-markdown :deep(hr) {
  height: 0;
  margin: 12px 0;
  border: none;
  border-top: 1px solid var(--line);
}

.agent-markdown :deep(table) {
  display: block;
  width: 100%;
  margin: 8px 0;
  overflow-x: auto;
  border-collapse: collapse;
  font-size: 11.5px;
}
.agent-markdown :deep(th),
.agent-markdown :deep(td) {
  padding: 5px 8px;
  border: 1px solid var(--line);
  text-align: left;
  vertical-align: top;
}
.agent-markdown :deep(th) { color: var(--text-2); background: rgba(255, 255, 255, .03); }

.agent-md-image { color: var(--text-3); font-size: 11px; }
</style>
