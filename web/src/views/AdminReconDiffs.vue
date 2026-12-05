<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'
import AdminTabs from '../components/AdminTabs.vue'

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 0, label: '待处理' },
  { value: 1, label: '已处理' },
  { value: 2, label: '已忽略' }
]

const STATUS = {
  0: { text: '待处理', cls: 'is-wait' },
  1: { text: '已处理', cls: 'is-handled' },
  2: { text: '已忽略', cls: 'is-ignored' }
}

const TYPE_LABEL = {
  CHANNEL_ONLY: '渠道有本地无',
  LOCAL_ONLY: '本地有渠道无',
  AMOUNT_MISMATCH: '金额不一致',
  STATUS_MISMATCH: '状态不一致'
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

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')
const amount = (v) => {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  return Number.isNaN(n) ? '¥' + v : '¥' + n.toFixed(2)
}
const billDateText = (v) => (v ? String(v).slice(0, 10) : '—')

onMounted(load)
</script>

<template>
  <div class="page">
    <section class="head">
      <p class="eyebrow">Admin</p>
      <h1 class="hero-title" style="font-size:clamp(28px,4vw,42px);margin-top:14px">
        对账<span class="gold-text">差异</span>
      </h1>
      <p class="hero-sub">渠道账单与本地流水比对后落库的差异；这里只做人工标记，不自动修数据。</p>
    </section>

    <AdminTabs />

    <div class="filters panel">
      <el-select v-model="status" class="f-status" placeholder="全部状态">
        <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>

      <el-date-picker v-model="billDate" class="f-date" type="date"
                      value-format="YYYY-MM-DD" placeholder="账单日期" clearable />

      <div class="filter-actions">
        <button class="btn-gold" @click="search">查询</button>
        <button class="btn-ghost" @click="reset">重置</button>
        <button class="btn-ghost" @click="refresh">刷新</button>
      </div>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有符合条件的对账差异">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="账单日期" width="110">
            <template #default="{ row }">{{ billDateText(row.billDate) }}</template>
          </el-table-column>

          <el-table-column label="渠道" width="100">
            <template #default="{ row }"><span class="dim">{{ row.channel || '—' }}</span></template>
          </el-table-column>

          <el-table-column label="订单号" min-width="200">
            <template #default="{ row }"><span class="order-no">{{ row.orderNo || '—' }}</span></template>
          </el-table-column>

          <el-table-column label="差异类型" min-width="150">
            <template #default="{ row }">
              <div>{{ TYPE_LABEL[row.type] || row.type }}</div>
              <div class="dim">{{ row.type }}</div>
            </template>
          </el-table-column>

          <el-table-column label="本地金额" width="110">
            <template #default="{ row }"><span class="amount">{{ amount(row.localAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="渠道金额" width="110">
            <template #default="{ row }"><span class="amount">{{ amount(row.channelAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <span class="status-pill" :class="STATUS[row.status]?.cls">
                {{ STATUS[row.status]?.text || row.status }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="创建时间" width="170">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="220" fixed="right">
            <template #default="{ row }">
              <template v-if="row.status === 0">
                <button class="btn-ghost btn-sm" :disabled="updatingId !== null"
                        @click="mark(row, 1)">标记已处理</button>
                <button class="btn-ghost btn-sm is-muted" :disabled="updatingId !== null"
                        @click="mark(row, 2)">忽略</button>
              </template>
              <span v-else class="dim">已结案</span>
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
.head { padding: 10px 0 22px; }
.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  padding: 14px 16px;
  margin-bottom: 18px;
}
.f-status { flex: 0 0 140px; width: 140px; }
.f-date { flex: 0 0 170px; width: 170px; }
.filter-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-left: auto;
  flex: 0 0 auto;
  flex-wrap: wrap;
}
.table-wrap { overflow: hidden; }
.table-wrap .btn-ghost { white-space: nowrap; }
.table-wrap .btn-ghost + .btn-ghost { margin-left: 6px; }
.order-no { font-family: var(--font-serif); font-size: 13px; letter-spacing: .02em; }
.amount { font-family: var(--font-serif); color: var(--gold-4); }
.status-pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 11.5px;
  letter-spacing: .04em;
  border: 1px solid var(--line-2);
}
.status-pill.is-wait {
  color: var(--gold-4);
  background: rgba(217, 182, 78, .1);
  border-color: rgba(217, 182, 78, .35);
}
.status-pill.is-handled {
  color: var(--ok);
  background: rgba(127, 174, 106, .1);
  border-color: rgba(127, 174, 106, .3);
}
.status-pill.is-ignored {
  color: var(--text-3);
  background: rgba(255, 255, 255, .03);
  border-color: rgba(255, 255, 255, .08);
}
.btn-ghost.is-muted { color: var(--text-3); border-color: var(--line); }
.btn-ghost.is-muted:hover { color: var(--text-1); background: rgba(255, 255, 255, .04); }
.btn-ghost[disabled] { opacity: .4; cursor: not-allowed; }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }
@media (max-width: 760px) {
  .f-status, .f-date { flex: 1 1 100%; width: 100%; }
  .filter-actions { flex: 1 1 100%; margin-left: 0; width: 100%; }
  .filter-actions .btn-gold, .filter-actions .btn-ghost { flex: 1; }
}
</style>
