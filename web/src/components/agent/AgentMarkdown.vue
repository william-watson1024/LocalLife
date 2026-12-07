<script setup>
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { renderMarkdown } from './markdown'

const props = defineProps({
  content: { type: String, default: '' }
})

const router = useRouter()
const rendered = computed(() => renderMarkdown(props.content))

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
  color: var(--ink);
  font-size: 14px;
  line-height: 1.8;
  word-break: break-word;
}
.agent-markdown :deep(> :first-child) { margin-top: 0; }
.agent-markdown :deep(> :last-child) { margin-bottom: 0; }

.agent-markdown :deep(p) { margin: 0 0 8px; }
.agent-markdown :deep(h1),
.agent-markdown :deep(h2),
.agent-markdown :deep(h3),
.agent-markdown :deep(h4) {
  margin: 16px 0 8px;
  font-family: var(--font-display);
  font-weight: 700;
  line-height: 1.4;
  letter-spacing: .01em;
}
.agent-markdown :deep(h1) { font-size: 20px; }
.agent-markdown :deep(h2) { font-size: 18px; }
.agent-markdown :deep(h3),
.agent-markdown :deep(h4) { font-size: 16px; }

.agent-markdown :deep(ul),
.agent-markdown :deep(ol) {
  margin: 4px 0 8px;
  padding-left: 20px;
}
.agent-markdown :deep(li) { margin: 2px 0; }
.agent-markdown :deep(li > p) { margin: 0; }

.agent-markdown :deep(strong) { font-weight: 700; }
.agent-markdown :deep(em) { color: var(--ink-soft); }
.agent-markdown :deep(a) {
  color: var(--ink);
  text-decoration: none;
  border-bottom: 2px solid var(--lime);
  transition: background .16s ease;
}
.agent-markdown :deep(a:hover) {
  background: var(--lime);
}

.agent-markdown :deep(code) {
  padding: 1px 5px;
  border: 1px solid var(--line-2);
  border-radius: 0;
  background: var(--ink-3);
  color: var(--ink);
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 12px;
}
.agent-markdown :deep(pre) {
  margin: 8px 0;
  padding: 12px;
  overflow-x: auto;
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--ink-3);
}
.agent-markdown :deep(pre code) {
  padding: 0;
  border: none;
  background: none;
  color: var(--ink);
  font-size: 12px;
  line-height: 1.7;
}

.agent-markdown :deep(blockquote) {
  margin: 8px 0;
  padding: 8px 12px;
  border-left: 4px solid var(--ink);
  background: var(--ink-3);
  color: var(--ink-soft);
}
.agent-markdown :deep(blockquote p) { margin: 0; }

.agent-markdown :deep(hr) {
  height: 0;
  margin: 16px 0;
  border: none;
  border-top: 2px solid var(--ink);
}

.agent-markdown :deep(table) {
  display: block;
  width: 100%;
  margin: 8px 0;
  overflow-x: auto;
  border-collapse: collapse;
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.agent-markdown :deep(th),
.agent-markdown :deep(td) {
  padding: 6px 8px;
  border: 1px solid var(--line-2);
  text-align: left;
  vertical-align: top;
}
.agent-markdown :deep(th) { color: var(--ink); background: var(--ink-3); font-weight: 700; }

.agent-md-image { color: var(--ink-mute); font-size: 12px; }
</style>
