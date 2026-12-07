<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { Bell } from '@element-plus/icons-vue'
import { merchantApi } from '../api'
import { usePagedList } from '../composables/usePagedList'
import PageState from './PageState.vue'

// 铃铛 + 消息抽屉。组件自己轮询未读数，挂载/卸载由 MerchantShell 的登录状态控制，
// 退出登录时随 shell 一起卸载，定时器在 onBeforeUnmount 清理。
const drawer = ref(false)
const tab = ref('unread')
const unreadCount = ref(0)
let pollTimer = null
let countSeq = 0

const { list, total, hasMore, loading, loadingMore, load } = usePagedList(
  (page, size) => merchantApi.notifications({
    unreadOnly: tab.value === 'unread',
    page,
    size
  }),
  20
)

const badge = computed(() => (unreadCount.value > 99 ? '99+' : String(unreadCount.value)))

const TYPE_META = {
  ORDER_PAID: { label: '订单支付', cls: 'type-order' },
  REFUND_APPLIED: { label: '退款申请', cls: 'type-refund' },
  REFUND_SETTLED: { label: '退款完成', cls: 'type-refund' },
  REFUND_MANUAL_DONE: { label: '人工退款', cls: 'type-refund' },
  COUPON_TASK_DONE: { label: '发券完成', cls: 'type-coupon' },
  COUPON_TASK_FAILED: { label: '发券失败', cls: 'type-warn' },
  VERIFY_CONFLICT: { label: '核销异常', cls: 'type-warn' }
}

function typeMeta(type) {
  return TYPE_META[type] || { label: type || '通知', cls: '' }
}

async function refreshUnread() {
  // 轮询可能和「标记已读」并发：只认最后一次发出的请求结果，避免旧计数覆盖新计数
  const seq = ++countSeq
  try {
    const data = await merchantApi.unreadCount()
    if (seq === countSeq) unreadCount.value = Number(data?.count) || 0
  } catch {
    // 轮询失败静默处理，下一轮再试；请求层的错误提示对后台轮询太吵
  }
}

function openDrawer() {
  drawer.value = true
  load(true).catch(() => {})
  refreshUnread()
}

function pickTab(key) {
  if (tab.value === key) return
  tab.value = key
  load(true).catch(() => {})
}

async function markRead(row) {
  if (row.readAt) return
  try {
    await merchantApi.readNotification(row.id)
    await Promise.allSettled([refreshUnread(), load(true)])
  } catch {
    // 请求层已提示；保持列表不变，用户可以重试
  }
}

async function markAll() {
  if (unreadCount.value === 0) return
  try {
    await merchantApi.readAllNotifications()
    await Promise.allSettled([refreshUnread(), load(true)])
  } catch {
    // 请求层已提示
  }
}

function fmt(t) {
  return t ? String(t).replace('T', ' ').slice(0, 16) : ''
}

onMounted(() => {
  refreshUnread()
  pollTimer = setInterval(refreshUnread, 30000)
})

onBeforeUnmount(() => {
  if (pollTimer) clearInterval(pollTimer)
  pollTimer = null
})
</script>

<template>
  <button
    type="button"
    class="mn-bell"
    :class="{ 'is-active': unreadCount > 0 }"
    :aria-label="unreadCount > 0 ? `消息通知，${unreadCount} 条未读` : '消息通知'"
    @click="openDrawer"
  >
    <el-icon :size="16"><Bell /></el-icon>
    <span v-if="unreadCount > 0" class="mn-badge">{{ badge }}</span>
  </button>

  <el-drawer
    v-model="drawer"
    title="消息通知"
    size="min(420px, 92vw)"
    :append-to-body="true"
  >
    <div class="mn-toolbar">
      <div class="mn-tabs">
        <button type="button" class="chip" :class="{ 'chip-plain': tab !== 'unread' }"
                :aria-pressed="tab === 'unread'" @click="pickTab('unread')">
          未读<span v-if="unreadCount" class="mn-tab-count">{{ unreadCount }}</span>
        </button>
        <button type="button" class="chip" :class="{ 'chip-plain': tab !== 'all' }"
                :aria-pressed="tab === 'all'" @click="pickTab('all')">全部</button>
      </div>
      <button type="button" class="btn-text" :disabled="unreadCount === 0" @click="markAll">
        全部已读
      </button>
    </div>

    <PageState
      :loading="loading"
      :empty="!list.length"
      :empty-text="tab === 'unread' ? '暂无未读通知' : '暂无通知'"
    >
      <ul class="mn-list">
        <li v-for="n in list" :key="n.id" class="mn-item" :class="{ 'is-unread': !n.readAt }">
          <div class="mn-item-head">
            <span class="mn-type" :class="typeMeta(n.type).cls">{{ typeMeta(n.type).label }}</span>
            <span class="mn-time">{{ fmt(n.createdAt) }}</span>
          </div>
          <p class="mn-item-title">{{ n.title }}</p>
          <p class="mn-item-content">{{ n.content }}</p>
          <div class="mn-item-foot">
            <span v-if="n.refId" class="mn-ref" :title="n.refId">{{ n.refId }}</span>
            <button v-if="!n.readAt" type="button" class="btn-text mn-read" @click="markRead(n)">
              标为已读
            </button>
          </div>
        </li>
      </ul>

      <div v-if="hasMore" class="mn-more">
        <button type="button" class="btn-ghost btn-sm" :disabled="loadingMore" @click="load(false)">
          {{ loadingMore ? '加载中…' : `加载更多（共 ${total} 条）` }}
        </button>
      </div>
    </PageState>
  </el-drawer>
</template>

<style scoped>
/* ---------- 黑板上的铃铛 ---------- */
.mn-bell {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  width: 34px;
  height: 34px;
  padding: 0;
  border: 1.5px solid rgba(255, 255, 255, .35);
  border-radius: 0;
  background: transparent;
  color: #fff;
  cursor: pointer;
  transition: color .16s ease, border-color .16s ease, background .16s ease;
}
.mn-bell:hover { background: var(--lime); border-color: var(--lime); color: var(--ink); }
.mn-bell.is-active { border-color: rgba(255, 255, 255, .7); }
.mn-badge {
  position: absolute;
  top: -7px;
  right: -7px;
  min-width: 18px;
  height: 18px;
  padding: 0 4px;
  background: var(--lime);
  border: 1px solid var(--ink);
  color: var(--ink);
  font-size: 11px;
  font-weight: 800;
  font-variant-numeric: tabular-nums;
  line-height: 16px;
  text-align: center;
  letter-spacing: 0;
}

/* ---------- 抽屉 ---------- */
.mn-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 12px;
  border-bottom: 2px solid var(--ink);
}
.mn-tabs { display: flex; align-items: center; gap: 8px; }
.mn-tabs .chip {
  cursor: pointer;
  font-family: var(--font-sans);
  line-height: 1.4;
  user-select: none;
}
.mn-tab-count {
  margin-left: 4px;
  padding: 0 5px;
  background: var(--ink);
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  line-height: 16px;
}
.mn-toolbar .btn-text[disabled] { opacity: .35; cursor: not-allowed; }

.mn-list { list-style: none; margin: 0; padding: 0; }
.mn-item {
  position: relative;
  padding: 16px 4px 16px 20px;
  border-bottom: 1px solid var(--line);
}
.mn-item.is-unread::before {
  content: "";
  position: absolute;
  left: 0;
  top: 21px;
  width: 8px;
  height: 8px;
  background: var(--lime);
  border: 1px solid var(--ink);
}
.mn-item-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.mn-type {
  display: inline-flex;
  align-items: center;
  padding: 1px 8px;
  border: 1.5px solid var(--ink);
  background: #fff;
  font-size: 12px;
  font-weight: 700;
  line-height: 1.6;
  letter-spacing: .04em;
  color: var(--ink);
  white-space: nowrap;
}
.mn-type.type-refund { border-color: var(--line-2); color: var(--ink-mute); }
.mn-type.type-coupon { border-color: var(--ok); color: var(--ok); }
.mn-type.type-warn { border-color: var(--danger); color: var(--danger); }
.mn-time {
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  letter-spacing: .02em;
  color: var(--ink-mute);
  white-space: nowrap;
}
.mn-item-title {
  margin: 12px 0 0;
  font-size: 15px;
  font-weight: 700;
  line-height: 1.5;
  color: var(--ink);
}
.mn-item-content {
  margin: 8px 0 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-soft);
  word-break: break-word;
}
.mn-item-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 8px;
}
.mn-ref {
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  color: var(--ink-mute);
}
.mn-read { flex: 0 0 auto; padding: 4px 8px; font-size: 14px; white-space: nowrap; }
.mn-more { text-align: center; margin-top: 24px; }

/* PageState 是共享组件，这里只兜底它旧的金色发光菱形（建议 lead 在 PageState 统一改成空心墨黑菱形） */
:deep(.empty-mark) {
  border: 1.5px solid var(--ink);
  background: transparent;
  box-shadow: none;
  opacity: 1;
}
</style>
