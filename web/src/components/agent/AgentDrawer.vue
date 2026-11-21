<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ChatDotRound, Clock, Close, Plus } from '@element-plus/icons-vue'
import { api, streamAgentChat } from '../../api'
import { auth } from '../../store/auth'
import { formatTime, makeCard } from './agentFormat'
import AgentMessage from './AgentMessage.vue'

const props = defineProps({
  modelValue: { type: Boolean, default: false }
})
const emit = defineEmits(['update:modelValue'])

const router = useRouter()
const open = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v)
})

const isMobile = ref(false)
const drawerSize = computed(() => (isMobile.value ? '100%' : '420px'))

const input = ref('')
const messages = ref([])
const streaming = ref(false)
const conversationId = ref(null)
const scroller = ref(null)
const pinned = ref(true)
const historyOpen = ref(false)
const conversations = ref([])
const historyLoading = ref(false)
const historyError = ref('')

const QUICK_QUESTIONS = [
  '国贸附近火锅 2 人 300 包间',
  '我最近有哪些订单',
  '帮我出示上次买的到店券',
  '帮我看看有哪些可用优惠券'
]

let seq = 0
let controller = null
let activeTurn = null
let disposed = false
let mql = null
let historySeq = 0

function nextId() {
  seq += 1
  return seq
}

function syncMobile(e) {
  isMobile.value = e.matches
}

function onScroll() {
  const el = scroller.value
  if (!el) return
  pinned.value = el.scrollHeight - el.scrollTop - el.clientHeight < 80
}

function scrollToBottom(force = false) {
  if (!force && !pinned.value) return
  const el = scroller.value
  if (!el) return
  nextTick(() => {
    if (scroller.value) scroller.value.scrollTop = scroller.value.scrollHeight
  })
}

function abortActive() {
  streaming.value = false
  const turn = activeTurn
  if (!turn) return
  turn.cancelled = true
  turn.message.streaming = false
  if (!turn.message.error) turn.message.error = '已停止生成'
  finishRunningTools(turn.message, '已停止')
  try { controller?.abort() } catch { /* ignore */ }
  controller = null
  activeTurn = null
}

function stop() {
  abortActive()
}

function newSession() {
  historySeq += 1
  abortActive()
  messages.value = []
  conversationId.value = null
  input.value = ''
  pinned.value = true
  historyOpen.value = false
  historyError.value = ''
  historyLoading.value = false
}

function redirectToLogin() {
  auth.logout()
  const current = router.currentRoute.value
  if (current.path !== '/login') {
    router.push({ path: '/login', query: { redirect: current.fullPath } })
  }
}

function goLogin() {
  open.value = false
  redirectToLogin()
}

function finishRunningTools(assistant, text) {
  if (!assistant?.tools) return
  for (const tool of assistant.tools) {
    if (tool.status === 'running') {
      tool.status = 'error'
      tool.summary = text
    }
  }
}

function handleTool(assistant, data) {
  if (!data || !data.callId) return
  if (!assistant.tools) assistant.tools = []
  let tool = assistant.tools.find((t) => t.callId === data.callId)
  if (!tool) {
    tool = { callId: data.callId, name: data.name, status: 'running', summary: '' }
    assistant.tools.push(tool)
  }
  tool.name = data.name || tool.name

  if (data.status === 'start') {
    tool.status = 'running'
    tool.summary = ''
    return
  }
  tool.status = data.status === 'error' ? 'error' : 'ok'
  tool.summary = data.summary || ''

  // 只有成功返回的 ui 才挂卡片；action 类型留给确认卡，不在这里渲染。
  if (data.status === 'ok' && data.data) {
    const card = makeCard(data.data, data.callId)
    if (card) {
      if (!assistant.cards) assistant.cards = []
      // 多次搜索/翻页只保留最新候选列表，确保「第二张」只有一种可见序号。
      if (card.type === 'orders') assistant.cards = assistant.cards.filter((c) => c.type !== 'orders')
      const duplicate = assistant.cards.some((c) => c.id === card.id || (
        card.type === 'voucher' && c.type === 'voucher' && c.data.item?.orderNo === card.data.item?.orderNo
      ))
      if (!duplicate) assistant.cards.push(card)
    }
    if (data.data.type === 'action' && data.data.action) {
      addAction(assistant, data.data.action)
    }
  }
}

function addAction(assistant, action) {
  if (!action?.actionId) return
  if (!assistant.actions) assistant.actions = []
  const existing = assistant.actions.find((a) => a.actionId === action.actionId)
  if (existing) Object.assign(existing, action)
  else assistant.actions.push({ status: 'PENDING', ...action })
}

async function loadConversations(silent = true) {
  if (!auth.token) return
  if (!silent) {
    historyLoading.value = true
    historyError.value = ''
  }
  try {
    const data = await api.agentConversations({ silent: true })
    conversations.value = Array.isArray(data) ? data : []
    historyError.value = ''
  } catch (e) {
    if (e?.unauthorized || e?.code === 401) {
      redirectToLogin()
      return
    }
    if (!silent) historyError.value = e?.message || '会话加载失败'
  } finally {
    if (!silent) historyLoading.value = false
  }
}

function toggleHistory() {
  historyOpen.value = !historyOpen.value
  if (historyOpen.value) loadConversations(false)
}

async function openConversation(c) {
  if (!c?.id) return
  const requestSeq = ++historySeq
  abortActive()
  historyLoading.value = true
  historyError.value = ''

  try {
    const data = await api.agentConversation(c.id)
    if (requestSeq !== historySeq || disposed) return
    conversationId.value = data?.id ?? c.id
    const rows = Array.isArray(data?.messages) ? data.messages : []
    messages.value = rows
      .filter((m) => m && (m.role === 'user' || m.role === 'assistant') && String(m.content || '').trim())
      .map((m) => ({
        id: nextId(),
        role: m.role,
        text: String(m.content),
        error: '',
        streaming: false,
        tools: [],
        cards: (Array.isArray(m.cards) ? m.cards : []).map((card, index) => makeCard(card, `history-${m.id}-${index}`)).filter(Boolean),
        actions: []
      }))
    historyOpen.value = false
    pinned.value = true
    scrollToBottom(true)
  } catch (e) {
    if (e?.unauthorized || e?.code === 401) {
      redirectToLogin()
      return
    }
    if (requestSeq === historySeq) historyError.value = e?.message || '会话加载失败'
  } finally {
    if (requestSeq === historySeq) historyLoading.value = false
  }
}

function onActionUpdate({ actionId, patch }) {
  if (!actionId || !patch) return
  for (const message of messages.value) {
    const action = message.actions?.find((a) => a.actionId === actionId)
    if (action) {
      Object.assign(action, patch)
      break
    }
  }
}

async function send(text = input.value) {
  const content = String(text ?? '').trim()
  if (!content || streaming.value) return
  if (!auth.token) {
    goLogin()
    return
  }

  input.value = ''
  historyOpen.value = false
  const user = { id: nextId(), role: 'user', text: content }
  const draft = {
    id: nextId(),
    role: 'assistant',
    text: '',
    error: '',
    streaming: true,
    tools: [],
    cards: [],
    actions: []
  }
  messages.value.push(user, draft)
  // push 之后要从响应式数组里取回代理对象，后续事件才能触发重渲染。
  const assistant = messages.value[messages.value.length - 1]
  streaming.value = true
  pinned.value = true
  scrollToBottom(true)

  const turn = { message: assistant, done: false, failed: false, cancelled: false }
  activeTurn = turn
  controller = new AbortController()

  try {
    await streamAgentChat({
      conversationId: conversationId.value,
      message: content,
      signal: controller.signal,
      onEvent: ({ event, data }) => {
        if (turn.cancelled || disposed) return
        if (event === 'meta') {
          if (data?.conversationId != null) conversationId.value = data.conversationId
        } else if (event === 'message') {
          if (typeof data?.content === 'string') assistant.text = data.content
        } else if (event === 'done') {
          turn.done = true
          assistant.streaming = false
        } else if (event === 'tool') {
          handleTool(assistant, data)
        } else if (event === 'action_required') {
          addAction(assistant, data)
        } else if (event === 'error') {
          turn.failed = true
          finishRunningTools(assistant, '查询失败')
          assistant.error = data?.message || '回复生成失败，请稍后再试'
          assistant.streaming = false
        }
        scrollToBottom()
      }
    })
    if (!turn.cancelled && !turn.done && !turn.failed) {
      finishRunningTools(assistant, '连接中断')
      assistant.error = '连接中断，可重试'
    }
  } catch (e) {
    // 401 时 auth.logout() 可能已经触发 launcher 卸载，必须抢在 disposed 检查前跳登录。
    if (e?.unauthorized || e?.code === 401) {
      if (!disposed && !turn.cancelled) assistant.error = '登录已过期，请重新登录'
      redirectToLogin()
      return
    }
    if (turn.cancelled || disposed || e?.aborted || e?.name === 'AbortError') return
    if (e?.status === 429) {
      assistant.error = '对话过于频繁，请稍后再试'
    } else {
      assistant.error = e?.message || '请求失败，请稍后再试'
    }
  } finally {
    if (!turn.cancelled) {
      assistant.streaming = false
      if (streaming.value) streaming.value = false
    }
    if (activeTurn === turn) {
      activeTurn = null
      controller = null
    }
    if (!disposed) {
      scrollToBottom()
      if (!turn.cancelled && auth.token) loadConversations(true)
    }
  }
}

function onKeydown(e) {
  if (e.key !== 'Enter' || e.shiftKey) return
  if (e.isComposing || e.keyCode === 229) return
  e.preventDefault()
  send()
}

function ask(q) {
  input.value = q
  send(q)
}

watch(
  () => props.modelValue,
  (visible) => {
    if (visible) {
      pinned.value = true
      scrollToBottom(true)
      loadConversations(true)
    } else {
      abortActive()
    }
  }
)

onMounted(() => {
  mql = window.matchMedia('(max-width: 640px)')
  isMobile.value = mql.matches
  mql.addEventListener('change', syncMobile)
})

onBeforeUnmount(() => {
  disposed = true
  abortActive()
  if (mql) mql.removeEventListener('change', syncMobile)
})
</script>

<template>
  <el-drawer
    v-model="open"
    direction="rtl"
    :size="drawerSize"
    :with-header="false"
    :show-close="false"
    class="agent-drawer"
    append-to-body
  >
    <div class="agent-shell">
      <header class="agent-head">
        <div class="agent-brand">
          <span class="agent-logo" aria-hidden="true">
            <el-icon :size="17"><ChatDotRound /></el-icon>
          </span>
          <div class="agent-brand-text">
            <h2>本地生活助手</h2>
            <p>找店 · 比价 · 下单</p>
          </div>
        </div>

        <div class="agent-head-actions">
          <button
            type="button"
            class="agent-icon-btn"
            :class="{ active: historyOpen }"
            title="历史会话"
            aria-label="历史会话"
            @click="toggleHistory"
          >
            <el-icon :size="16"><Clock /></el-icon>
          </button>
          <button type="button" class="agent-icon-btn" title="新会话" aria-label="新会话" @click="newSession">
            <el-icon :size="16"><Plus /></el-icon>
          </button>
          <button type="button" class="agent-icon-btn" title="关闭" aria-label="关闭" @click="open = false">
            <el-icon :size="16"><Close /></el-icon>
          </button>
        </div>
      </header>

      <div v-if="historyOpen" class="agent-history">
        <div class="agent-history-head">
          <span>最近会话</span>
          <button type="button" class="agent-history-refresh" @click="loadConversations(false)">刷新</button>
        </div>

        <div v-if="historyLoading" class="agent-history-state">加载中…</div>
        <p v-else-if="historyError" class="agent-history-state is-error">{{ historyError }}</p>
        <p v-else-if="!conversations.length" class="agent-history-state">还没有历史会话</p>
        <div v-else class="agent-history-list">
          <button
            v-for="c in conversations"
            :key="c.id"
            type="button"
            class="agent-history-item"
            :class="{ active: c.id === conversationId }"
            @click="openConversation(c)"
          >
            <span class="agent-history-title">{{ c.title || '未命名会话' }}</span>
            <span class="agent-history-time">{{ formatTime(c.updatedAt) }}</span>
          </button>
        </div>
      </div>

      <div ref="scroller" class="agent-body" @scroll.passive="onScroll">
        <div v-if="!messages.length" class="agent-empty">
          <p class="agent-eyebrow">AI Concierge</p>
          <h3>今晚想吃点什么？</h3>
          <p class="agent-empty-sub">
            可以帮你找店、挑套餐、估算价格、查订单，也能直接出示买过的到店券码。下单前一定会先让你确认。
          </p>
          <div class="agent-quick">
            <button v-for="q in QUICK_QUESTIONS" :key="q" type="button" class="agent-quick-btn" @click="ask(q)">
              {{ q }}
            </button>
          </div>
        </div>

        <template v-if="open && !historyOpen">
          <AgentMessage
            v-for="m in messages"
            :key="m.id"
            :message="m"
            @action-update="onActionUpdate"
          />
        </template>
      </div>

      <footer class="agent-compose">
        <el-input
          v-model="input"
          type="textarea"
          :autosize="{ minRows: 1, maxRows: 4 }"
          resize="none"
          placeholder="问问附近好吃的、查订单、找优惠券…"
          @keydown="onKeydown"
        />
        <button
          v-if="streaming"
          type="button"
          class="agent-send is-stop"
          @click="stop"
        >停止</button>
        <button
          v-else
          type="button"
          class="agent-send"
          :disabled="!input.trim()"
          @click="send()"
        >发送</button>
      </footer>
    </div>
  </el-drawer>
</template>

<style scoped>
:global(.agent-drawer .el-drawer__body) {
  padding: 0;
  overflow: hidden;
}

.agent-shell {
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background:
    radial-gradient(520px 260px at 100% 0, rgba(217, 182, 78, .10), transparent 65%),
    linear-gradient(180deg, #121216, #0a0a0c);
}

.agent-head {
  flex: 0 0 auto;
  height: 64px;
  padding: 0 14px 0 16px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  border-bottom: 1px solid var(--line);
  background: rgba(5, 5, 6, .35);
}

.agent-brand {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}
.agent-logo {
  flex: 0 0 32px;
  width: 32px;
  height: 32px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  color: #241c05;
  background: linear-gradient(135deg, var(--gold-2), var(--gold-4));
  box-shadow: 0 4px 14px rgba(217, 182, 78, .18);
}
.agent-brand-text { min-width: 0; }
.agent-brand h2 {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 15px;
  font-weight: 600;
  letter-spacing: .08em;
  line-height: 1.2;
}
.agent-brand p {
  margin: 3px 0 0;
  color: var(--text-3);
  font-size: 10.5px;
  letter-spacing: .14em;
}

.agent-head-actions { display: flex; align-items: center; gap: 4px; }
.agent-icon-btn {
  width: 32px;
  height: 32px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: none;
  border-radius: 50%;
  color: var(--text-3);
  background: transparent;
  cursor: pointer;
  transition: color .2s ease, background .2s ease;
}
.agent-icon-btn:hover { color: var(--gold-4); background: rgba(217, 182, 78, .08); }
.agent-icon-btn.active { color: var(--gold-4); background: rgba(217, 182, 78, .11); }

.agent-history {
  flex: 0 0 auto;
  max-height: 44vh;
  display: flex;
  flex-direction: column;
  border-bottom: 1px solid var(--line);
  background: rgba(0, 0, 0, .22);
}
.agent-history-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 9px 14px 6px;
  color: var(--text-3);
  font-size: 10px;
  letter-spacing: .16em;
}
.agent-history-refresh {
  padding: 2px 4px;
  border: none;
  background: none;
  color: var(--gold-3);
  font-family: var(--font-sans);
  font-size: 10px;
  letter-spacing: .06em;
  cursor: pointer;
}
.agent-history-refresh:hover { color: var(--gold-4); }
.agent-history-list { overflow-y: auto; padding: 0 8px 8px; }
.agent-history-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  width: 100%;
  padding: 8px 8px 8px 10px;
  border: none;
  border-left: 2px solid transparent;
  border-radius: 0 8px 8px 0;
  background: transparent;
  color: var(--text-2);
  font-family: var(--font-sans);
  text-align: left;
  cursor: pointer;
  transition: background .18s ease, color .18s ease;
}
.agent-history-item:hover { background: rgba(255, 255, 255, .035); color: var(--text-1); }
.agent-history-item.active {
  border-left-color: var(--gold-3);
  background: rgba(217, 182, 78, .07);
  color: var(--text-1);
}
.agent-history-title {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  line-height: 1.5;
}
.agent-history-time {
  flex: 0 0 auto;
  color: var(--text-3);
  font-size: 9.5px;
  letter-spacing: .02em;
}
.agent-history-state {
  margin: 0;
  padding: 8px 14px 14px;
  color: var(--text-3);
  font-size: 11px;
  line-height: 1.6;
}
.agent-history-state.is-error { color: #e79a97; }

.agent-body {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 18px 16px 8px;
  scrollbar-width: thin;
}

.agent-empty {
  padding: 30px 6px 10px;
}
.agent-eyebrow {
  margin: 0;
  color: var(--gold-3);
  font-size: 10px;
  letter-spacing: .3em;
  text-transform: uppercase;
  opacity: .85;
}
.agent-empty h3 {
  margin: 12px 0 0;
  font-family: var(--font-serif);
  font-size: 24px;
  font-weight: 600;
  letter-spacing: .04em;
  line-height: 1.35;
}
.agent-empty-sub {
  margin: 12px 0 0;
  color: var(--text-2);
  font-size: 12.5px;
  line-height: 1.85;
}
.agent-quick {
  margin-top: 22px;
  display: flex;
  flex-direction: column;
  gap: 9px;
}
.agent-quick-btn {
  width: 100%;
  padding: 11px 13px;
  border: 1px solid var(--line);
  border-radius: 11px;
  background: rgba(255, 255, 255, .025);
  color: var(--text-2);
  font-size: 12.5px;
  line-height: 1.5;
  text-align: left;
  cursor: pointer;
  transition: border-color .2s ease, color .2s ease, background .2s ease;
}
.agent-quick-btn::before {
  content: "↗";
  margin-right: 8px;
  color: var(--gold-3);
  font-size: 11px;
}
.agent-quick-btn:hover {
  border-color: var(--line-2);
  color: var(--text-1);
  background: rgba(217, 182, 78, .06);
}

.agent-compose {
  flex: 0 0 auto;
  display: flex;
  align-items: flex-end;
  gap: 8px;
  padding: 12px 14px calc(12px + env(safe-area-inset-bottom));
  border-top: 1px solid var(--line);
  background: rgba(5, 5, 6, .62);
  backdrop-filter: blur(14px);
}
.agent-compose :deep(.el-textarea) { flex: 1 1 auto; min-width: 0; }
.agent-compose :deep(.el-textarea__inner) {
  min-height: 40px !important;
  padding: 10px 12px;
  border-radius: 13px;
  font-family: var(--font-sans);
  font-size: 13.5px;
  line-height: 1.6;
  color: var(--text-1);
  background: rgba(255, 255, 255, .04) !important;
  box-shadow: 0 0 0 1px var(--line) inset !important;
}
.agent-compose :deep(.el-textarea__inner:focus) {
  box-shadow: 0 0 0 1px var(--gold-3) inset !important;
}

.agent-send {
  flex: 0 0 auto;
  height: 40px;
  padding: 0 18px;
  border: none;
  border-radius: 999px;
  color: #241c05;
  background: linear-gradient(135deg, var(--gold-2), var(--gold-4) 48%, var(--gold-2));
  font-size: 12.5px;
  font-weight: 600;
  letter-spacing: .1em;
  cursor: pointer;
  transition: filter .2s ease, opacity .2s ease;
}
.agent-send:hover:not(:disabled) { filter: brightness(1.06); }
.agent-send:disabled { opacity: .35; cursor: not-allowed; }
.agent-send.is-stop {
  color: var(--gold-4);
  background: transparent;
  border: 1px solid var(--line-2);
}
.agent-send.is-stop:hover { background: rgba(217, 182, 78, .07); }

@media (max-width: 640px) {
  .agent-shell { height: 100%; }
  .agent-head { height: 58px; }
  .agent-body { padding: 14px 13px 6px; }
  .agent-compose { padding: 9px 11px calc(9px + env(safe-area-inset-bottom)); }
  .agent-compose :deep(.el-textarea__inner) { font-size: 16px; }
  .agent-empty { padding-top: 20px; }
  .agent-empty h3 { font-size: 22px; }
  .agent-history { max-height: 50vh; }
}
</style>
