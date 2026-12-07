<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 0, label: '待处理' },
  { value: 1, label: '已处理' },
  { value: 2, label: '已忽略' }
]

const STATUS = {
  0: { text: '待处理', cls: 'status-10' },
  1: { text: '已处理', cls: '' },
  2: { text: '已忽略', cls: 'status-30' }
}

const TYPE_LABEL = {
  CHANNEL_ONLY: '仅渠道有',
  LOCAL_ONLY: '仅本地有',
  AMOUNT_MISMATCH: '金额不一致',
  STATUS_MISMATCH: '状态不一致'
}

/** 渠道枚举中文化；未命中回退原值，新渠道不会显示空 */
const CHANNEL_LABEL = {
  ALIPAY: '支付宝',
  WECHAT: '微信'
}

const status = ref('')
const billDate = ref('')
const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const updatingId = ref(null)
let loadSeq = 0

/** 窄屏换成差异卡列表，和 AdminOrders 的 narrow 分支同法 */
const narrow = ref(false)
let narrowQuery = null
function syncNarrow(e) { narrow.value = e.matches }

function currentParams() {
  return {
    status: status.value === '' ? undefined : status.value,
    billDate: billDate.value || undefined,
    page: page.value,
    size: size.value
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const res = await api.adminReconDiffs(currentParams())
    if (seq !== loadSeq) return
    list.value = res.records
    total.value = res.total
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function search() {
  page.value = 1
  load()
}

function reset() {
  status.value = ''
  billDate.value = ''
  page.value = 1
  load()
}

function refresh() {
  load()
}

/** 只看待处理时，最后一条被结案后当前页可能越界，回退一页再拉 */
async function reloadAfterMark() {
  if (status.value === 0 && list.value.length === 1 && page.value > 1) page.value -= 1
  await load()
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

async function mark(row, target) {
  const handled = target === 1
  try {
    await ElMessageBox.confirm(
      handled
        ? `确认把差异 #${row.id}（${row.orderNo || '无订单号'}）标记为已处理？只改标记，不会修复订单、流水或退款单。`
        : `确认忽略差异 #${row.id}（${row.orderNo || '无订单号'}）？忽略后不再出现在待处理列表。`,
      handled ? '标记已处理' : '忽略差异',
      { confirmButtonText: '确定', cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  if (updatingId.value !== null) return
  updatingId.value = row.id
  try {
    await api.adminUpdateReconDiffStatus(row.id, target)
    ElMessage.success(handled ? '已标记为已处理' : '已忽略')
    await reloadAfterMark()
  } catch {
    // 可能已被别人处理：刷新一次，让页面回到真实状态
    await reloadAfterMark()
  } finally {
    updatingId.value = null
  }
}

const amount = (v) => {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  return Number.isNaN(n) ? '¥' + v : '¥' + n.toFixed(2)
}
const billDateText = (v) => (v ? String(v).slice(0, 10) : '—')
const channelText = (v) => (v ? (CHANNEL_LABEL[v] || v) : '—')
/** 落库时间只到分钟，和另外两个财务页一致 */
const timeText = (t) => (t ? String(t).replace('T', ' ').slice(5, 16) : '')
const timeFull = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '')

/** 差额：两边金额都有且不相等时才显示，|本地 − 渠道|，纯前端减法 */
function diffText(row) {
  const local = row.localAmount
  const channel = row.channelAmount
  if (local === null || local === undefined || local === ''
    || channel === null || channel === undefined || channel === '') return '—'
  const delta = Number(local) - Number(channel)
  if (!Number.isFinite(delta) || Math.abs(delta) < 0.005) return '—'
  return '差 ¥' + Math.abs(delta).toFixed(2)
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
      <p class="eyebrow">对账差异<template v-if="total"> · {{ total }} 条</template></p>
      <h1 class="page-title">对账<span class="accent-text">差异</span></h1>
    </header>

    <div class="filters panel">
      <el-select v-model="status" class="f-status" placeholder="全部状态">
        <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>

      <div class="f-date">
        <el-date-picker v-model="billDate" type="date" style="width:100%"
                        value-format="YYYY-MM-DD" placeholder="账单日期" clearable />
      </div>

      <div class="filter-actions">
        <button class="btn-primary" @click="search">查询</button>
        <button class="btn-ghost" @click="reset">重置</button>
        <button class="btn-ghost" @click="refresh">刷新</button>
      </div>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有符合条件的对账差异">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" style="width:100%" :show-header="false">
          <el-table-column label="差异" min-width="0">
            <template #default="{ row }">
              <div class="diff-card">
                <div class="diff-head">
                  <span class="diff-type">{{ TYPE_LABEL[row.type] || row.type }}</span>
                  <span class="status-pill" :class="STATUS[row.status]?.cls">
                    {{ STATUS[row.status]?.text || row.status }}
                  </span>
                </div>
                <p class="diff-amounts">
                  本地 <strong>{{ amount(row.localAmount) }}</strong>
                  <span class="diff-sep">/</span>
                  渠道 <strong>{{ amount(row.channelAmount) }}</strong>
                  <span v-if="diffText(row) !== '—'" class="diff-delta">{{ diffText(row) }}</span>
                </p>
                <p class="diff-meta">
                  {{ billDateText(row.billDate) }}<template v-if="row.createdAt"> · 落库 {{ timeText(row.createdAt) }}</template>
                  · {{ channelText(row.channel) }}
                </p>
                <p class="diff-meta order-no" :title="row.orderNo || ''">{{ row.orderNo || '—' }}</p>
                <div v-if="row.status === 0" class="diff-actions">
                  <button class="btn-ghost btn-sm" :disabled="updatingId !== null"
                          @click="mark(row, 1)">标记已处理</button>
                  <button class="btn-ghost btn-sm is-muted" :disabled="updatingId !== null"
                          @click="mark(row, 2)">忽略</button>
                </div>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="账单日期" width="112">
            <template #default="{ row }">
              <div>{{ billDateText(row.billDate) }}</div>
              <!-- 列窄，只放时间；完整落库时间在 title 里 -->
              <div v-if="row.createdAt" class="dim" :title="'落库时间 ' + timeFull(row.createdAt)">
                {{ timeText(row.createdAt) }}
              </div>
            </template>
          </el-table-column>

          <el-table-column label="渠道" width="72">
            <template #default="{ row }"><span class="dim">{{ channelText(row.channel) }}</span></template>
          </el-table-column>

          <el-table-column label="订单号" min-width="132">
            <template #default="{ row }">
              <span class="order-no" :title="row.orderNo || ''">{{ row.orderNo || '—' }}</span>
            </template>
          </el-table-column>

          <el-table-column label="差异类型" min-width="100">
            <template #default="{ row }">
              <div>{{ TYPE_LABEL[row.type] || row.type }}</div>
            </template>
          </el-table-column>

          <el-table-column label="本地金额" width="96" align="right">
            <template #default="{ row }"><span class="amount">{{ amount(row.localAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="渠道金额" width="96" align="right">
            <template #default="{ row }"><span class="amount">{{ amount(row.channelAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="差额" width="92" align="right">
            <template #default="{ row }">
              <span :class="diffText(row) === '—' ? 'dim' : 'diff-delta'">{{ diffText(row) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="88">
            <template #default="{ row }">
              <span class="status-pill" :class="STATUS[row.status]?.cls">
                {{ STATUS[row.status]?.text || row.status }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="180" fixed="right">
            <template #default="{ row }">
              <template v-if="row.status === 0">
                <button class="btn-ghost btn-sm" :disabled="updatingId !== null"
                        @click="mark(row, 1)">标记已处理</button>
                <button class="btn-ghost btn-sm is-muted" :disabled="updatingId !== null"
                        @click="mark(row, 2)">忽略</button>
              </template>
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

.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: stretch;
  gap: 12px;
  padding: 16px;
  margin-bottom: 20px;
}
.filters :deep(.el-input__wrapper),
.filters :deep(.el-select__wrapper) {
  min-height: 40px;
  border-radius: 0;
  background: #fff !important;
  box-shadow: inset 0 0 0 2px var(--ink) !important;
}
.filters :deep(.el-input__wrapper.is-focus),
.filters :deep(.el-select__wrapper.is-focused) {
  box-shadow: inset 0 0 0 2px var(--ink), 0 0 0 3px var(--lime) !important;
}
.f-status { flex: 0 0 148px; width: 148px; }
.f-date { flex: 0 0 172px; width: 172px; }
.filter-actions {
  display: flex;
  align-items: stretch;
  gap: 8px;
  margin-left: auto;
  flex: 0 0 auto;
  flex-wrap: wrap;
}
.filter-actions .btn-primary,
.filter-actions .btn-ghost { height: 40px; padding: 0 20px; }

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
  padding: 4px 9px;
  font-size: 14px;
  white-space: nowrap;
}
.table-wrap .btn-ghost + .btn-ghost { margin-left: 6px; }
.order-no {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 13px;
  color: var(--ink-soft);
}
.amount {
  font-weight: 800;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
/* 差额是这一页真正要看的数，比两侧金额略小但更深 */
.diff-delta {
  font-size: 13px;
  font-weight: 700;
  color: var(--danger);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.btn-ghost.is-muted { color: var(--ink-mute); border-color: var(--line-2); }
.btn-ghost.is-muted:hover { background: var(--ink-3); color: var(--ink); }
.btn-ghost[disabled] { opacity: .35; cursor: not-allowed; }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* 窄屏差异卡：类型 / 两金额 + 差额 / 日期渠道 / 订单号 / 动作 */
.diff-card { display: flex; flex-direction: column; gap: 4px; padding: 4px 0; }
.diff-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.diff-type {
  font-family: var(--font-display);
  font-size: 15px;
  font-weight: 700;
  color: var(--ink);
}
.diff-amounts {
  display: flex;
  align-items: baseline;
  gap: 6px;
  flex-wrap: wrap;
  margin: 2px 0 0;
  font-size: 13px;
  color: var(--ink-soft);
}
.diff-amounts strong {
  font-size: 16px;
  font-weight: 800;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.diff-sep { color: var(--line-2); }
.diff-delta { margin-left: 4px; }
.diff-meta {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
  font-variant-numeric: tabular-nums;
}
.diff-meta.order-no { font-size: 12px; }
.diff-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 8px; }
.diff-actions .btn-ghost + .btn-ghost { margin-left: 0; }

@media (max-width: 760px) {
  .f-status, .f-date { flex: 1 1 100%; width: 100%; }
  .filter-actions {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    margin-left: 0;
    width: 100%;
  }
  .filter-actions .btn-primary,
  .filter-actions .btn-ghost { width: 100%; padding: 0 8px; }
}
/* 窄屏下操作列不再吸边：固定列会盖住大半屏，订单号被截断 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
}
</style>
