<script setup>
import { computed, onMounted, ref } from 'vue'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 0, label: '待打款' },
  { value: 1, label: '已打款' }
]

const STATUS = {
  0: { text: '待打款', cls: 'status-10' },
  1: { text: '已打款', cls: 'status-20' }
}

const summary = ref({
  pendingAmount: 0,
  pendingCount: 0,
  paidAmount: 0,
  paidCount: 0,
  monthVerifiedCount: 0,
  monthVerifiedAmount: 0
})
const summaryLoading = ref(false)
const status = ref('')
const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
let loadSeq = 0

// 金额统一带千分位，KPI 和表格保持同一套数字写法
const money = (v) => Number(v || 0).toLocaleString('zh-CN', {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2
})
const count = (v) => Number(v || 0)
// 0 值不铺荧光绿：绿色只留给真正需要强调的非零数字
const isZero = (v) => !Number(v)
const dayText = (v) => (v ? String(v).slice(0, 10) : '—')
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

function percent(v) {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v) * 100
  if (Number.isNaN(n)) return String(v)
  return n.toFixed(2).replace(/\.?0+$/, '') + '%'
}

function currentParams() {
  return {
    status: status.value === '' ? undefined : status.value,
    page: page.value,
    size: size.value
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const res = await merchantApi.settlements(currentParams())
    // 快速切筛选 / 翻页时只让最后一次请求落地
    if (seq !== loadSeq) return
    list.value = res.records
    total.value = res.total
  } catch {
    // 请求层已经提示；保留当前列表，不把页面清空
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function loadSummary() {
  summaryLoading.value = true
  try {
    const data = await merchantApi.settlementSummary()
    if (data) summary.value = data
  } catch {
    // 请求层已经提示；统计卡保留上一次的数字
  } finally {
    summaryLoading.value = false
  }
}

function refresh() {
  loadSummary()
  load()
}

function search() {
  page.value = 1
  load()
}

function reset() {
  status.value = ''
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

onMounted(() => {
  if (loggedIn.value) refresh()
})
</script>

<template>
  <MerchantShell wide>
    <MerchantLogin v-if="!loggedIn" @success="refresh" />

    <template v-else>
      <section class="ms-head">
        <p class="eyebrow">结算口径</p>
        <h1 class="ms-title">结算账单</h1>
        <p class="ms-sub">
          按核销日归集本店已核销订单的实付金额，扣除平台佣金后即为应结金额。
        </p>
        <p class="ms-notice">
          <span class="chip">只记账</span>
          <span>平台只记录账单与打款状态，不做线上资金划转；打款进度以平台线下到账为准。</span>
        </p>
      </section>

      <section class="ms-stats" :class="{ 'is-loading': summaryLoading }">
        <article class="ms-stat">
          <div class="ms-stat-head">
            <span class="ms-stat-label">待打款</span>
            <span class="ms-stat-window">应结金额</span>
          </div>
          <p class="ms-stat-amount" :class="{ 'is-zero': isZero(summary.pendingAmount) }">
            <span class="ms-currency">¥</span><span class="ms-num">{{ money(summary.pendingAmount) }}</span>
          </p>
          <p class="ms-stat-meta"><b>{{ count(summary.pendingCount) }}</b> 笔账单</p>
        </article>

        <article class="ms-stat">
          <div class="ms-stat-head">
            <span class="ms-stat-label">已打款</span>
            <span class="ms-stat-window">累计</span>
          </div>
          <p class="ms-stat-amount" :class="{ 'is-zero': isZero(summary.paidAmount) }">
            <span class="ms-currency">¥</span><span class="ms-num">{{ money(summary.paidAmount) }}</span>
          </p>
          <p class="ms-stat-meta"><b>{{ count(summary.paidCount) }}</b> 笔账单</p>
        </article>

        <article class="ms-stat">
          <div class="ms-stat-head">
            <span class="ms-stat-label">本月核销</span>
            <span class="ms-stat-window">核销口径</span>
          </div>
          <p class="ms-stat-amount" :class="{ 'is-zero': isZero(summary.monthVerifiedAmount) }">
            <span class="ms-currency">¥</span><span class="ms-num">{{ money(summary.monthVerifiedAmount) }}</span>
          </p>
          <p class="ms-stat-meta"><b>{{ count(summary.monthVerifiedCount) }}</b> 笔已核销</p>
        </article>
      </section>

      <div class="ms-toolbar">
        <el-select v-model="status" class="ms-status" placeholder="全部状态">
          <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                     :label="s.label" :value="s.value" />
        </el-select>
        <div class="ms-toolbar-actions">
          <button class="btn-primary" @click="search">查询</button>
          <button class="btn-ghost" @click="reset">重置</button>
          <button class="btn-ghost" @click="refresh">刷新</button>
        </div>
      </div>

      <PageState :loading="loading" :empty="!list.length"
                 empty-text="还没有结算账单，等核销产生后次日生成">
        <div class="panel ms-table-wrap">
          <table class="ms-table">
            <thead>
              <tr>
                <th>结算日</th>
                <th class="num">核销笔数</th>
                <th class="num">核销金额</th>
                <th class="num">佣金</th>
                <th class="num">应结金额</th>
                <th>状态</th>
                <th>打款时间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in list" :key="r.periodDate">
                <td class="ms-day">{{ dayText(r.periodDate) }}</td>
                <td class="num ms-num-cell">{{ count(r.orderCount) }} 笔</td>
                <td class="num ms-money">¥{{ money(r.grossAmount) }}</td>
                <td class="num">
                  <div class="ms-commission">
                    <span>{{ percent(r.commissionRate) }}</span>
                    <span class="ms-dim">−¥{{ money(r.commissionAmount) }}</span>
                  </div>
                </td>
                <td class="num"><span class="ms-net">¥{{ money(r.netAmount) }}</span></td>
                <td>
                  <span class="status-pill" :class="STATUS[r.status]?.cls">
                    {{ STATUS[r.status]?.text || r.status }}
                  </span>
                </td>
                <td class="ms-time">{{ fmt(r.paidAt) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </PageState>

      <div v-if="total > 0" class="ms-pager">
        <el-pagination background layout="total, sizes, prev, pager, next"
                       :total="total" :current-page="page" :page-size="size"
                       :page-sizes="[10, 20, 50]"
                       @current-change="onPage" @size-change="onSize" />
      </div>
    </template>
  </MerchantShell>
</template>

<style scoped>
.ms-head { padding-top: 8px; }
.ms-title {
  margin: 16px 0 0;
  font-size: clamp(30px, 4.4vw, 44px);
  line-height: 1.12;
  letter-spacing: 0;
}
.ms-sub {
  margin: 12px 0 0;
  max-width: 640px;
  font-size: 14px;
  line-height: 1.8;
  color: var(--text-2);
}
.ms-notice {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin: 24px 0 0;
  padding: 16px;
  border: 2px solid var(--ink);
  background: var(--ink-3);
  font-size: 14px;
  line-height: 1.75;
  color: var(--text-2);
}

/* ---------- KPI：数字压在荧光绿底条上 ---------- */
.ms-stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  margin-top: 24px;
  border: 2px solid var(--ink);
  background: var(--ink-1);
  transition: opacity .2s ease;
}
.ms-stats.is-loading { opacity: .55; }
.ms-stat {
  padding: 24px;
  border-left: 1px solid var(--line);
}
.ms-stat:first-child { border-left: 0; }
.ms-stat-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
}
.ms-stat-label { font-size: 14px; font-weight: 700; letter-spacing: .04em; color: var(--ink); }
.ms-stat-window { font-size: 12px; color: var(--text-3); }
.ms-stat-amount {
  display: flex;
  align-items: baseline;
  gap: 4px;
  margin: 16px 0 0;
  font-variant-numeric: tabular-nums;
}
.ms-currency { font-size: 20px; font-weight: 800; }
.ms-num {
  padding: 0 8px;
  font-size: clamp(28px, 3.4vw, 40px);
  font-weight: 800;
  line-height: 1.16;
  letter-spacing: -.02em;
  background: var(--lime);
  color: var(--ink);
}
/* 0 值不铺荧光绿：绿色只留给真正需要强调的非零数字 */
.ms-stat-amount.is-zero .ms-currency { color: var(--text-3); }
.ms-stat-amount.is-zero .ms-num { background: var(--ink-4); color: var(--text-3); }
.ms-stat-meta { margin: 12px 0 0; font-size: 13px; color: var(--text-3); }
.ms-stat-meta b {
  margin-right: 3px;
  font-size: 16px;
  font-weight: 800;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}

/* ---------- 筛选与表格 ---------- */
.ms-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin: 32px 0 16px;
}
.ms-status { width: 160px; }
.ms-toolbar-actions { display: flex; align-items: center; gap: 8px; margin-left: auto; }

.ms-table-wrap {
  overflow-x: auto;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.ms-table { width: 100%; min-width: 860px; border-collapse: collapse; }
.ms-table th {
  padding: 12px 16px;
  text-align: left;
  background: var(--ink-3);
  border-bottom: 1px solid var(--ink);
  border-right: 1px solid var(--line);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .06em;
  color: var(--ink);
  white-space: nowrap;
}
.ms-table th:last-child { border-right: 0; }
.ms-table td {
  padding: 16px;
  vertical-align: middle;
  border-bottom: 1px solid var(--line);
  border-right: 1px solid var(--line);
  font-size: 14px;
}
.ms-table td:last-child { border-right: 0; }
.ms-table tbody tr:last-child td { border-bottom: 0; }
.ms-table tbody tr:hover { background: rgba(217, 255, 74, .22); }
.ms-table th.num { text-align: right; }
.ms-table .num { text-align: right; font-variant-numeric: tabular-nums; white-space: nowrap; }

.ms-day { white-space: nowrap; color: var(--text-1); font-variant-numeric: tabular-nums; }
.ms-num-cell { color: var(--text-2); }
.ms-money { color: var(--text-2); }
.ms-commission { display: flex; flex-direction: column; gap: 2px; white-space: nowrap; }
.ms-dim { font-size: 12px; color: var(--text-3); font-variant-numeric: tabular-nums; }
.ms-net { font-size: 16px; font-weight: 800; color: var(--ink); }
.ms-time { font-size: 13px; color: var(--text-2); white-space: nowrap; font-variant-numeric: tabular-nums; }
.ms-pager { display: flex; justify-content: flex-end; margin-top: 16px; }

@media (max-width: 760px) {
  .ms-stats { grid-template-columns: 1fr; }
  .ms-stat { border-left: 0; border-top: 1px solid var(--line); }
  .ms-stat:first-child { border-top: 0; }
  .ms-toolbar { align-items: stretch; }
  .ms-status { width: 100%; }
  .ms-toolbar-actions { margin-left: 0; width: 100%; }
  .ms-toolbar-actions .btn-primary,
  .ms-toolbar-actions .btn-ghost { flex: 1; }
}
</style>