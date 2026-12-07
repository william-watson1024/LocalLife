<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'

// 人工通道（需人工 → 已确认退款）在前，自动通道（待退款 → 退款中 → 失败 → 已完成）在后
const TABS = [
  { value: 4, label: '需人工' },
  { value: 5, label: '已确认退款' },
  { value: 0, label: '待退款' },
  { value: 3, label: '退款中' },
  { value: 2, label: '失败' },
  { value: 1, label: '已完成' }
]

const REASON = {
  ORDER_CLOSED: '关单后到账',
  DUPLICATE_PAY: '重复支付',
  USER_CANCEL: '用户申请'
}

const status = ref(4)
const list = ref([])
const loading = ref(true)
const page = ref(1)
const size = ref(20)
const total = ref(0)
let loadSeq = 0

/** 窄屏换成退款单卡列表，和 AdminOrders 的 narrow 分支同法 */
const narrow = ref(false)
let narrowQuery = null
function syncNarrow(e) { narrow.value = e.matches }

async function load() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const res = await api.refunds({ status: status.value, page: page.value, size: size.value })
    // 切 tab / 翻页很快时，只让最后一次请求的结果落地
    if (seq !== loadSeq) return
    list.value = res.records
    total.value = res.total
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function pick(value) {
  status.value = value
  page.value = 1
  load()
}

function onPage(p) {
  if (p === page.value) return
  page.value = p
  load()
}

function onSize(s) {
  if (s === size.value) return
  size.value = s
  page.value = 1
  load()
}

/** 金额统一两位小数；时间统一到分钟 */
const money = (v) => Number(v || 0).toFixed(2)
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')

const emptyText = computed(() => {
  const tab = TABS.find((t) => t.value === status.value)
  return `没有「${tab ? tab.label : '退款单'}」的退款单`
})

/** 尝试 / 查询 / 结算失败三个计数器压成一行小字，全 0 不显示 */
function retryText(row) {
  const retry = Number(row.retryCount || 0)
  const query = Number(row.queryCount || 0)
  const fail = Number(row.settleFailCount || 0)
  if (!retry && !query && !fail) return ''
  return `尝试 ${retry} / 查询 ${query} · 结算失败 ${fail}`
}

/**
 * 人工处理：二次确认后调用 resolve，语义是「确认已线下退款」。
 * 后端会把订单 70→80、回补库存/券并把退款单标记为 5（已确认）；
 * 重复点击/别人已经处理过会返回业务错误，这里统一提示后刷新列表。
 */
async function resolve(row) {
  try {
    await ElMessageBox.confirm(
      `确认订单 ${row.orderNo}（¥${money(row.amount)}）已完成线下退款？`
        + '将回补库存/券并关闭订单，此操作不可撤销。',
      '确认已线下退款',
      { confirmButtonText: '确认已退款', cancelButtonText: '再想想', type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await api.resolveRefund(row.orderNo)
    ElMessage.success('已确认线下退款，库存/券已回补，订单已关闭')
    await load()
  } catch { /* 请求层已提示 */ }
}

onMounted(() => {
  if (typeof window !== 'undefined' && window.matchMedia) {
    narrowQuery = window.matchMedia('(max-width: 820px)')
    narrow.value = narrowQuery.matches
    narrowQuery.addEventListener('change', syncNarrow)
  }
  load()
})

onUnmounted(() => {
  narrowQuery?.removeEventListener('change', syncNarrow)
})
</script>

<template>
  <div class="page">
    <header class="page-head">
      <p class="eyebrow">退款单<template v-if="total"> · {{ total }} 笔</template></p>
      <h1 class="page-title">退款<span class="accent-text">处理</span></h1>
    </header>

    <div class="tabs-bar">
      <button v-for="t in TABS" :key="t.value" type="button" class="chip"
              :class="{ 'chip-plain': status !== t.value }"
              @click="pick(t.value)">{{ t.label }}</button>
      <button class="btn-ghost tabs-refresh" @click="load">刷新</button>
    </div>

    <PageState :loading="loading" :empty="!list.length" :empty-text="emptyText">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" style="width:100%" :show-header="false">
          <el-table-column label="退款单" min-width="0">
            <template #default="{ row }">
              <div class="refund-card">
                <span class="order-no" :title="row.orderNo">{{ row.orderNo }}</span>
                <p class="refund-line">
                  <span class="refund-amount">¥{{ money(row.amount) }}</span>
                  <span class="refund-reason">{{ REASON[row.reason] || row.reason }}</span>
                </p>
                <p v-if="row.lastError" class="refund-error">{{ row.lastError }}</p>
                <p class="refund-meta">
                  更新 {{ fmt(row.updatedAt) }}<template v-if="retryText(row)"> · {{ retryText(row) }}</template>
                </p>
                <div v-if="status === 4" class="refund-actions">
                  <button class="btn-ghost btn-sm" @click="resolve(row)">确认已退款</button>
                </div>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="订单号" min-width="176">
            <template #default="{ row }">
              <span class="order-no" :title="row.orderNo">{{ row.orderNo }}</span>
              <span class="order-time">{{ fmt(row.updatedAt) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="金额" width="110" align="right">
            <template #default="{ row }">
              <span class="num">¥{{ money(row.amount) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="原因" width="120">
            <template #default="{ row }">{{ REASON[row.reason] || row.reason }}</template>
          </el-table-column>
          <el-table-column label="失败原因" min-width="232">
            <template #default="{ row }">
              <div class="fail-text">{{ row.lastError || '—' }}</div>
              <div v-if="retryText(row)" class="dim">{{ retryText(row) }}</div>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="128" fixed="right">
            <template #default="{ row }">
              <!-- 只有「需人工」tab 才需要人工处理入口，其他状态不显示 -->
              <button v-if="status === 4" class="btn-ghost btn-sm" @click="resolve(row)">
                确认已退款
              </button>
              <span v-else class="dim">—</span>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </PageState>

    <div v-if="total > 0" class="pager">
      <el-pagination background layout="total, sizes, prev, pager, next"
                     :total="total" :current-page="page" :page-size="size"
                     :page-sizes="[10, 20, 50]"
                     @current-change="onPage" @size-change="onSize" />
    </div>
  </div>
</template>

<style scoped>
.page-head {
  padding: 8px 0 24px;
  margin-bottom: 24px;
  border-bottom: 2px solid var(--ink);
}
.page-title {
  margin: 12px 0 0;
  font-size: clamp(30px, 3.6vw, 42px);
  line-height: 1.12;
  letter-spacing: -.01em;
}

.tabs-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 20px;
}
.tabs-bar .chip {
  font-family: var(--font-sans);
  font-size: 14px;
  cursor: pointer;
}
.tabs-refresh { margin-left: auto; }
.tabs-refresh:hover { background: var(--lime); }

.table-wrap { overflow: hidden; }
.table-wrap :deep(.el-table) {
  font-size: 14px;
  font-variant-numeric: tabular-nums;
}
.table-wrap :deep(th.el-table__cell) {
  font-size: 13px;
  letter-spacing: .02em;
}
.table-wrap :deep(.el-table__header-wrapper th.el-table__cell) {
  border-bottom: 2px solid var(--ink);
}
.table-wrap .btn-ghost {
  padding: 4px 10px;
  font-size: 14px;
  white-space: nowrap;
}
/* 金额是这一页的主信息：字号和字重压过其他列 */
.num {
  font-size: 16px;
  font-weight: 800;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.order-no {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 13px;
  color: var(--ink-mute);
}
.order-time {
  display: block;
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--text-3);
  font-variant-numeric: tabular-nums;
}
.fail-text { line-height: 1.6; color: var(--text-3); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* 窄屏退款单卡：订单号 / 金额+原因 / 失败原因 / 更新与计数 / 动作 */
.refund-card { display: flex; flex-direction: column; gap: 4px; padding: 4px 0; }
.refund-line {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
  margin: 2px 0 0;
}
.refund-amount {
  font-size: 20px;
  font-weight: 800;
  line-height: 1.2;
  letter-spacing: -.01em;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.refund-reason { font-size: 13px; color: var(--ink-soft); }
.refund-error {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
}
.refund-meta {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
  font-variant-numeric: tabular-nums;
}
.refund-actions { display: flex; justify-content: flex-end; margin-top: 8px; }

@media (max-width: 760px) {
  .tabs-refresh { margin-left: 0; width: 100%; }
}
/* 窄屏下操作列不再吸边：固定列会盖住大半屏，订单号被截断 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
}
</style>
