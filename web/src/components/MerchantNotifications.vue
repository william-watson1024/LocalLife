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
    aria-label="消息通知"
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
        <span class="chip" :class="{ 'chip-plain': tab !== 'unread' }" @click="pickTab('unread')">
          未读<span v-if="unreadCount" class="mn-tab-count">{{ unreadCount }}</span>
        </span>
        <span class="chip" :class="{ 'chip-plain': tab !== 'all' }" @click="pickTab('all')">全部</span>
      </div>
      <button class="btn-text" :disabled="unreadCount === 0" @click="markAll">全部已读</button>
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
            <span v-if="n.refId" class="mn-ref">{{ n.refId }}</span>
            <button v-if="!n.readAt" class="btn-text mn-read" @click="markRead(n)">标为已读</button>
          </div>
        </li>
      </ul>

      <div v-if="hasMore" class="mn-more">
        <button class="btn-ghost btn-sm" :disabled="loadingMore" @click="load(false)">
          {{ loadingMore ? '加载中…' : `加载更多（共 ${total} 条）` }}
        </button>
      </div>
    </PageState>
  </el-drawer>
</template>

<style scoped>
.mn-bell {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  padding: 0;
  border: 1px solid transparent;
  border-radius: 50%;
  background: transparent;
  color: var(--text-2);
  cursor: pointer;
  transition: color .18s ease, border-color .18s ease, background .18s ease;
}
.mn-bell:hover { color: var(--gold-4); border-color: var(--line-2); background: rgba(201, 162, 39, .08); }
.mn-bell.is-active { color: var(--gold-3); }
.mn-badge {
  position: absolute;
  top: -3px;
  right: -6px;
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 999px;
  background: var(--danger);
  color: #fff;
  font-size: 9.5px;
  font-weight: 600;
  line-height: 16px;
  text-align: center;
  letter-spacing: 0;
}

.mn-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--line);
}
.mn-tabs { display: flex; align-items: center; gap: 8px; }
.mn-tabs .chip { cursor: pointer; user-select: none; }
.mn-tab-count {
  margin-left: 5px;
  padding: 0 5px;
  border-radius: 999px;
  background: rgba(217, 182, 78, .16);
  font-size: 10.5px;
  line-height: 15px;
}
.mn-toolbar .btn-text[disabled] { opacity: .35; cursor: not-allowed; }

.mn-list { list-style: none; margin: 0; padding: 0; }
.mn-item {
  position: relative;
  padding: 16px 4px 15px 14px;
  border-bottom: 1px solid rgba(255, 255, 255, .05);
}
.mn-item.is-unread::before {
  content: "";
  position: absolute;
  left: 0;
  top: 20px;
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: var(--gold-3);
  box-shadow: 0 0 8px rgba(217, 182, 78, .7);
}
.mn-item-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.mn-type {
  display: inline-flex;
  align-items: center;
  padding: 1px 8px;
  border: 1px solid var(--line-2);
  border-radius: 999px;
  font-size: 10px;
  letter-spacing: .08em;
  color: var(--gold-4);
  background: rgba(217, 182, 78, .06);
  white-space: nowrap;
}
.mn-type.type-refund { color: var(--text-2); border-color: rgba(255, 255, 255, .12); background: rgba(255, 255, 255, .03); }
.mn-type.type-coupon { color: var(--ok); border-color: rgba(127, 174, 106, .3); background: rgba(127, 174, 106, .08); }
.mn-type.type-warn { color: var(--danger); border-color: rgba(217, 83, 79, .3); background: rgba(217, 83, 79, .08); }
.mn-time { font-size: 10.5px; letter-spacing: .03em; color: var(--text-3); white-space: nowrap; }
.mn-item-title {
  margin: 10px 0 0;
  font-family: var(--font-serif);
  font-size: 15px;
  letter-spacing: .03em;
  color: var(--text-1);
}
.mn-item-content {
  margin: 7px 0 0;
  font-size: 12px;
  line-height: 1.8;
  color: var(--text-2);
  word-break: break-all;
}
.mn-item-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 8px;
}
.mn-ref {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 10.5px;
  color: var(--text-3);
}
.mn-read { padding: 2px 6px; font-size: 11.5px; }
.mn-more { text-align: center; margin-top: 22px; }
</style>
