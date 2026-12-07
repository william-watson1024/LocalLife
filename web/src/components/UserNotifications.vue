<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { Bell } from '@element-plus/icons-vue'
import { notificationApi } from '../api'
import { usePagedList } from '../composables/usePagedList'
import PageState from './PageState.vue'

// 顶部铃铛 + 用户消息抽屉。只做站内信，不发短信/推送。
// 组件挂载在 App.vue 的已登录用户区：登录后出现，退出登录时随导航一起卸载，
// 30 秒未读轮询的定时器在 onBeforeUnmount 清理。
const drawer = ref(false)
const tab = ref('unread')
const unreadCount = ref(0)
let pollTimer = null
let countSeq = 0

const { list, total, hasMore, loading, loadingMore, load } = usePagedList(
  (page, size) => notificationApi.list({
    unreadOnly: tab.value === 'unread',
    page,
    size
  }),
  20
)

const badge = computed(() => (unreadCount.value > 99 ? '99+' : String(unreadCount.value)))

const TYPE_META = {
  COUPON_RECEIVED: { label: '优惠券到账', cls: 'type-coupon' },
  ORDER_PAID: { label: '订单支付', cls: 'type-order' },
  ORDER_VERIFIED: { label: '核销成功', cls: 'type-order' },
  REFUND_APPLIED: { label: '退款申请', cls: 'type-refund' },
  REFUND_SETTLED: { label: '退款完成', cls: 'type-refund' }
}

function typeMeta(type) {
  return TYPE_META[type] || { label: type || '通知', cls: '' }
}

async function refreshUnread() {
  // 轮询可能和「标记已读」并发：只认最后一次发出的请求结果，避免旧计数覆盖新计数
  const seq = ++countSeq
  try {
    const data = await notificationApi.unreadCount()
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
    await notificationApi.read(row.id)
    await Promise.allSettled([refreshUnread(), load(true)])
  } catch {
    // 请求层已提示；保持列表不变，用户可以重试
  }
}

async function markAll() {
  if (unreadCount.value === 0) return
  try {
    await notificationApi.readAll()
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
    class="un-bell"
    :class="{ 'is-active': unreadCount > 0 }"
    aria-label="消息通知"
    @click="openDrawer"
  >
    <el-icon :size="16"><Bell /></el-icon>
    <span v-if="unreadCount > 0" class="un-badge">{{ badge }}</span>
  </button>

  <el-drawer
    v-model="drawer"
    title="消息通知"
    size="min(420px, 92vw)"
    :append-to-body="true"
    class="un-drawer"
  >
    <div class="un-toolbar">
      <div class="un-tabs">
        <button
          type="button"
          class="chip un-tab"
          :class="{ 'chip-plain': tab !== 'unread' }"
          @click="pickTab('unread')"
        >
          未读<span v-if="unreadCount" class="un-tab-count">{{ unreadCount }}</span>
        </button>
        <button
          type="button"
          class="chip un-tab"
          :class="{ 'chip-plain': tab !== 'all' }"
          @click="pickTab('all')"
        >全部</button>
      </div>
      <button class="btn-text un-mark-all" :disabled="unreadCount === 0" @click="markAll">全部已读</button>
    </div>

    <PageState
      :loading="loading"
      :empty="!list.length"
      :empty-text="tab === 'unread' ? '暂无未读消息' : '暂无消息'"
    >
      <ul class="un-list">
        <li v-for="n in list" :key="n.id" class="un-item" :class="{ 'is-unread': !n.readAt }">
          <div class="un-item-head">
            <span class="un-type" :class="typeMeta(n.type).cls">{{ typeMeta(n.type).label }}</span>
            <span class="un-time">{{ fmt(n.createdAt) }}</span>
          </div>
          <p class="un-item-title">{{ n.title }}</p>
          <p class="un-item-content">{{ n.content }}</p>
          <div class="un-item-foot">
            <span v-if="n.refId" class="un-ref">{{ n.refId }}</span>
            <button v-if="!n.readAt" class="btn-text un-read" @click="markRead(n)">标为已读</button>
          </div>
        </li>
      </ul>

      <div v-if="hasMore" class="un-more">
        <button class="btn-ghost btn-sm" :disabled="loadingMore" @click="load(false)">
          {{ loadingMore ? '加载中…' : `加载更多（共 ${total} 条）` }}
        </button>
      </div>
    </PageState>
  </el-drawer>
</template>

<style scoped>
/* 导航栏铃铛：黑底导航上的一块白贴纸；未读角标改用荧光绿方块 */
.un-bell {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  padding: 0;
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--ink-1);
  color: var(--ink);
  cursor: pointer;
  transition: background .16s ease, color .16s ease;
}
.un-bell:hover { background: var(--lime); color: var(--ink); }
.un-bell.is-active { color: var(--ink); }
.un-badge {
  position: absolute;
  top: -6px;
  right: -6px;
  min-width: 18px;
  height: 18px;
  padding: 0 4px;
  border: 1.5px solid var(--ink);
  border-radius: 0;
  background: var(--lime);
  color: var(--ink);
  font-size: 11px;
  font-weight: 800;
  line-height: 15px;
  text-align: center;
  letter-spacing: 0;
  font-variant-numeric: tabular-nums;
}

.un-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--line);
}
.un-tabs { display: flex; align-items: center; gap: 8px; }
.un-tab {
  padding: 6px 14px;
  border: 2px solid var(--ink);
  font-family: var(--font-sans);
  font-size: 14px;
  cursor: pointer;
}
.un-tab.chip-plain { border-color: var(--ink); background: #fff; color: var(--ink); }
.un-tab.chip-plain:hover { background: var(--lime); }
.un-tab-count {
  margin-left: 6px;
  padding: 0 5px;
  border: 1px solid var(--ink);
  background: var(--ink);
  color: #fff;
  font-size: 11px;
  line-height: 15px;
  font-variant-numeric: tabular-nums;
}
.un-mark-all { padding: 6px 0; font-size: 14px; }
.un-toolbar .btn-text[disabled] { opacity: .35; cursor: not-allowed; }

.un-list { list-style: none; margin: 0; padding: 0; }
.un-item {
  position: relative;
  padding: 16px 0 16px 20px;
  border-bottom: 1px solid var(--line);
}
/* 未读标记：荧光绿小方块，和空态/贴纸同一套语言 */
.un-item.is-unread::before {
  content: "";
  position: absolute;
  left: 0;
  top: 20px;
  width: 8px;
  height: 8px;
  border: 1px solid var(--ink);
  background: var(--lime);
}
.un-item-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.un-type {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border: 1.5px solid var(--ink);
  border-radius: 0;
  background: #fff;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .04em;
  color: var(--ink);
  white-space: nowrap;
}
.un-time {
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.un-item-title {
  margin: 12px 0 0;
  font-family: var(--font-display);
  font-size: 16px;
  font-weight: 700;
  line-height: 1.45;
  letter-spacing: .02em;
  color: var(--ink);
  overflow-wrap: anywhere;
}
.un-item-content {
  margin: 8px 0 0;
  font-size: 14px;
  line-height: 1.75;
  color: var(--ink-soft);
  overflow-wrap: anywhere;
}
.un-item-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 8px;
}
.un-ref {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.un-read { padding: 2px 0; font-size: 14px; }
.un-more { text-align: center; margin-top: 24px; }

@media (max-width: 430px) {
  .un-toolbar { flex-wrap: wrap; }
  .un-mark-all { margin-left: auto; }
}
</style>

<!-- 抽屉 teleport 到 body，标题栏/关闭按钮只能走非 scoped；统一挂在 .un-drawer 下 -->
<style>
.un-drawer {
  border-left: 2px solid var(--ink);
  background: #fff;
  box-shadow: none;
}
.un-drawer .el-drawer__header {
  margin: 0;
  padding: 20px 24px;
  border-bottom: 2px solid var(--ink);
}
.un-drawer .el-drawer__title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 22px;
  font-weight: 700;
  letter-spacing: .02em;
  color: var(--ink);
}
.un-drawer .el-drawer__close-btn {
  border-radius: 0;
  color: var(--ink);
  font-size: 18px;
}
.un-drawer .el-drawer__close-btn:hover { background: var(--lime); color: var(--ink); }
.un-drawer .el-drawer__body { padding: 20px 24px 24px; }
@media (max-width: 430px) {
  .un-drawer .el-drawer__header { padding: 16px 20px; }
  .un-drawer .el-drawer__body { padding: 16px 20px 20px; }
}
</style>
