<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { adminApi } from '../api'

const router = useRouter()

const DAYS = [
  { value: 7, label: '近 7 天' },
  { value: 30, label: '近 30 天' }
]

// 三组趋势指标共用同一份 trend 数据，用 chip 切换展示，不引入图表库
const METRICS = [
  { key: 'gmv', label: 'GMV', unit: '元' },
  { key: 'paidOrders', label: '支付订单', unit: '笔' },
  { key: 'verifiedOrders', label: '核销订单', unit: '笔' }
]

const ORDER_STATUS = {
  10: { text: '待支付', cls: 'status-10' },
  20: { text: '待核销', cls: 'status-20' },
  30: { text: '已取消', cls: 'status-30' },
  40: { text: '已超时', cls: 'status-40' },
  50: { text: '异常', cls: 'status-50' },
  60: { text: '已核销', cls: 'status-60' },
  70: { text: '退款中', cls: 'status-70' },
  80: { text: '已退款', cls: 'status-80' }
}

const days = ref(7)
const metric = ref('gmv')
const data = ref(null)
const loading = ref(true)
const error = ref('')
let loadSeq = 0

// 手机宽度下 6 列挤在 340px 里只剩订单号可见：收起次要列，让订单号/商家单行显示
const narrow = ref(false)
let narrowQuery = null
function syncNarrow(event) {
  narrow.value = event.matches
}

const totals = computed(() => data.value?.totals || {})
const today = computed(() => data.value?.today || {})
const trend = computed(() => (Array.isArray(data.value?.trend) ? data.value.trend : []))
const recentOrders = computed(() =>
  (Array.isArray(data.value?.recentOrders) ? data.value.recentOrders : [])
)

const money = (v) => Number(v || 0).toFixed(2)
const count = (v) => Number(v || 0)
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

const mainCards = computed(() => [
  {
    key: 'gmv',
    label: 'GMV',
    value: '¥' + money(totals.value.gmv),
    hint: `已支付 ${count(totals.value.paidOrders)} 笔`
  },
  {
    key: 'paid',
    label: '已支付订单',
    value: count(totals.value.paidOrders),
    unit: '笔',
    hint: `退款单 ${count(totals.value.refundOrders)} 笔`
  },
  {
    key: 'verified',
    label: '已核销',
    value: count(totals.value.verifiedOrders),
    unit: '笔',
    hint: `核销金额 ¥${money(totals.value.verifiedAmount)}`
  },
  {
    key: 'refund',
    label: '退款金额',
    value: '¥' + money(totals.value.refundAmount),
    hint: `退款单 ${count(totals.value.refundOrders)} 笔`
  }
])

// 待办卡：全部可点击，跳到对应处理页
const todos = computed(() => [
  {
    key: 'settlement',
    label: '待打款',
    value: '¥' + money(totals.value.pendingSettlementAmount),
    hint: `${count(totals.value.pendingSettlementCount)} 笔结算账单`,
    to: '/admin/settlements'
  },
  {
    key: 'refund',
    label: '待处理退款',
    value: count(totals.value.pendingRefundCount),
    unit: '笔',
    hint: '需人工或待退款',
    to: '/admin/refunds'
  },
  {
    key: 'coupon',
    label: '发券失败',
    value: count(totals.value.pendingCouponFailCount),
    unit: '个',
    hint: '待处理的失败任务',
    to: '/admin/coupon-task-fails'
  },
  {
    key: 'recon',
    label: '对账差异',
    value: count(totals.value.pendingReconCount),
    unit: '条',
    hint: '待人工核对',
    to: '/admin/recon-diffs'
  }
])

const todayItems = computed(() => [
  { label: '今日 GMV', value: '¥' + money(today.value.gmv) },
  { label: '今日支付', value: count(today.value.paidOrders) + ' 笔' },
  { label: '今日核销', value: count(today.value.verifiedOrders) + ' 笔' },
  { label: '今日退款', value: '¥' + money(today.value.refundAmount) }
])

const metricInfo = computed(() => METRICS.find((m) => m.key === metric.value) || METRICS[0])

function metricValue(row) {
  return Number(row?.[metric.value] || 0)
}

const trendMax = computed(() =>
  trend.value.reduce((max, row) => Math.max(max, metricValue(row)), 0)
)
const trendHasData = computed(() => trend.value.length > 0 && trendMax.value > 0)
const trendTotal = computed(() =>
  trend.value.reduce((sum, row) => sum + metricValue(row), 0)
)
const trendTotalText = computed(() =>
  metricInfo.value.unit === '元'
    ? '¥' + money(trendTotal.value)
    : count(trendTotal.value) + ' 笔'
)
const peakText = computed(() =>
  metricInfo.value.unit === '元'
    ? '¥' + money(trendMax.value)
    : count(trendMax.value) + ' 笔'
)

function barHeight(row) {
  if (!trendMax.value) return '0%'
  const v = metricValue(row)
  if (!v) return '0%'
  // 有数据的最小给 3%，避免小值看起来像没有
  return Math.max((v / trendMax.value) * 100, 3) + '%'
}

function barTitle(row) {
  const value = metricInfo.value.unit === '元'
    ? '¥' + money(metricValue(row))
    : count(metricValue(row)) + ' 笔'
  return `${row.date || ''} · ${metricInfo.value.label} ${value}`
}

function shortDate(value) {
  return value ? String(value).slice(5, 10) : ''
}

// 30 天时逐列标日期会挤在一起，只保留首尾和每 5 天
function showDateLabel(index) {
  const len = trend.value.length
  if (len <= 10) return true
  return index === 0 || index === len - 1 || index % 5 === 0
}

function orderStatus(row) {
  const s = ORDER_STATUS[row.orderStatus]
  return s || { text: row.orderStatus == null ? '—' : row.orderStatus, cls: '' }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.dashboard({ days: days.value })
    if (seq !== loadSeq) return
    data.value = res || null
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '看板加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function pickDays(value) {
  if (days.value === value) return
  days.value = value
  load()
}

function openOrder(orderNo) {
  if (!orderNo) return
  router.push({ path: '/admin/orders', query: { keyword: orderNo } })
}

onMounted(() => {
  if (typeof window !== 'undefined' && window.matchMedia) {
    narrowQuery = window.matchMedia('(max-width: 760px)')
    narrow.value = narrowQuery.matches
    narrowQuery.addEventListener('change', syncNarrow)
  }
  load()
})

onBeforeUnmount(() => {
  narrowQuery?.removeEventListener('change', syncNarrow)
})
</script>

<template>
  <div class="page">
    <section class="dash-head">
      <div>
        <p class="eyebrow">Admin</p>
        <h1 class="hero-title" style="font-size:clamp(28px,4vw,42px);margin-top:14px">
          运营<span class="gold-text">看板</span>
        </h1>
        <p class="hero-sub">
          平台经营概览与待办入口；金额与订单按所选窗口统计，今日摘要从 00:00 起算。
        </p>
        <p class="dash-scope">
          <span class="chip">近 {{ days }} 天</span>
          <span v-if="data">平台商家 {{ count(totals.merchants) }} 位 · 注册用户 {{ count(totals.users) }} 位</span>
          <span v-else-if="!error">数据加载中…</span>
          <span v-else>看板加载失败</span>
        </p>
      </div>

      <div class="dash-tools">
        <div class="dash-days">
          <span v-for="d in DAYS" :key="d.value" class="chip"
                :class="{ 'chip-plain': days !== d.value }"
                style="cursor:pointer" @click="pickDays(d.value)">{{ d.label }}</span>
        </div>
        <button class="btn-ghost" :disabled="loading" @click="load">
          {{ loading ? '刷新中…' : '刷新' }}
        </button>
      </div>
    </section>

    <div v-if="!data && loading" class="dash-loading panel">
      <el-skeleton :rows="8" animated />
    </div>

    <div v-else-if="!data" class="dash-error panel">
      <p class="dash-error-title">看板加载失败</p>
      <p class="dash-error-text">{{ error || '暂时没有拿到看板数据' }}</p>
      <button class="btn-gold" :disabled="loading" @click="load">
        {{ loading ? '重试中…' : '重试' }}
      </button>
    </div>

    <template v-else>
      <p v-if="error" class="dash-error-bar">
        <span>{{ error }}</span>
        <button class="btn-text" @click="load">重试</button>
      </p>

      <section class="dash-kpis" :class="{ 'is-loading': loading }">
        <article v-for="c in mainCards" :key="c.key" class="main-card panel"
                 :class="{ 'is-refund': c.key === 'refund' }">
          <div class="main-card-head">
            <span class="main-card-label">{{ c.label }}</span>
            <span class="main-card-window">近 {{ days }} 天</span>
          </div>
          <p class="main-card-value">
            {{ c.value }}<small v-if="c.unit">{{ c.unit }}</small>
          </p>
          <p class="main-card-hint">{{ c.hint }}</p>
        </article>
      </section>

      <section class="dash-todos" :class="{ 'is-loading': loading }">
        <router-link v-for="t in todos" :key="t.key" :to="t.to" class="todo panel panel-hover">
          <span class="todo-label">{{ t.label }}</span>
          <strong class="todo-value">
            {{ t.value }}<small v-if="t.unit">{{ t.unit }}</small>
          </strong>
          <span class="todo-hint">{{ t.hint }} <span class="todo-arrow">→</span></span>
        </router-link>
      </section>

      <section class="dash-mid" :class="{ 'is-loading': loading }">
        <div class="today panel">
          <div class="panel-head">
            <div>
              <h2 class="panel-title">今日摘要</h2>
              <p class="panel-sub">00:00 起</p>
            </div>
          </div>
          <div class="today-grid">
            <div v-for="item in todayItems" :key="item.label" class="today-item">
              <span class="today-label">{{ item.label }}</span>
              <strong class="today-value">{{ item.value }}</strong>
            </div>
          </div>
        </div>

        <div class="trend panel">
          <div class="panel-head trend-head">
            <div>
              <h2 class="panel-title">趋势</h2>
              <p class="panel-sub">
                近 {{ days }} 天 · {{ metricInfo.label }}合计 {{ trendTotalText }} · 峰值 {{ peakText }}
              </p>
            </div>
            <div class="trend-metrics">
              <span v-for="m in METRICS" :key="m.key" class="chip"
                    :class="{ 'chip-plain': metric !== m.key }"
                    style="cursor:pointer" @click="metric = m.key">{{ m.label }}</span>
            </div>
          </div>

          <div v-if="!trendHasData" class="chart-empty">
            <span class="chart-empty-mark">◇</span>
            <p>{{ trend.length ? '该指标在所选区间没有数据' : '暂无趋势数据' }}</p>
          </div>

          <div v-else class="chart-scroll">
            <div class="chart">
              <div v-for="(row, index) in trend" :key="row.date || index" class="chart-col">
                <div class="chart-bar-wrap">
                  <div class="chart-bar" :style="{ height: barHeight(row) }" :title="barTitle(row)"></div>
                </div>
                <span class="chart-date">{{ showDateLabel(index) ? shortDate(row.date) : '' }}</span>
              </div>
            </div>
          </div>
        </div>
      </section>

      <section class="recent panel" :class="{ 'is-loading': loading }">
        <div class="panel-head">
          <div>
            <h2 class="panel-title">最近订单</h2>
            <p class="panel-sub">按支付时间倒序，点订单号去订单页查看详情</p>
          </div>
          <router-link to="/admin/orders" class="btn-text recent-all">全部订单 →</router-link>
        </div>

        <div v-if="recentOrders.length" class="recent-table">
          <el-table :key="narrow ? 'narrow' : 'wide'" :data="recentOrders" style="width:100%">
            <el-table-column label="订单号" :min-width="narrow ? 114 : 200">
              <template #default="{ row }">
                <button class="recent-order-no" type="button" :title="row.orderNo"
                        @click="openOrder(row.orderNo)">
                  {{ row.orderNo }}
                </button>
              </template>
            </el-table-column>

            <el-table-column label="商家" :min-width="narrow ? 150 : 130">
              <template #default="{ row }">
                <span class="recent-merchant">{{ row.merchantName || '—' }}</span>
              </template>
            </el-table-column>

            <el-table-column v-if="!narrow" label="套餐" min-width="180">
              <template #default="{ row }">
                <span class="recent-product">{{ row.productTitle || '—' }}</span>
              </template>
            </el-table-column>

            <el-table-column label="实付" :width="narrow ? 74 : 110">
              <template #default="{ row }">
                <span class="recent-amount">¥{{ money(row.payAmount) }}</span>
              </template>
            </el-table-column>

            <el-table-column label="状态" :width="narrow ? 96 : 100">
              <template #default="{ row }">
                <span class="status-pill" :class="orderStatus(row).cls">{{ orderStatus(row).text }}</span>
              </template>
            </el-table-column>

            <el-table-column v-if="!narrow" label="支付时间" width="170">
              <template #default="{ row }"><span class="dim">{{ fmt(row.paidAt) }}</span></template>
            </el-table-column>
          </el-table>
        </div>

        <div v-else class="recent-empty">
          <span class="recent-empty-mark">◇</span>
          <p>暂无最近订单</p>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.dash-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
  flex-wrap: wrap;
  padding: 10px 0 24px;
}
.dash-scope {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin: 16px 0 0;
  font-size: 11.5px;
  letter-spacing: .06em;
  color: var(--text-3);
}
.dash-tools { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.dash-days { display: flex; align-items: center; gap: 7px; }
.dash-tools .btn-ghost[disabled] { opacity: .45; cursor: not-allowed; }

.dash-loading { padding: 28px; }
.dash-error {
  padding: 44px 28px;
  text-align: center;
}
.dash-error-title {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 20px;
  letter-spacing: .06em;
}
.dash-error-text { margin: 10px 0 20px; font-size: 12.5px; color: var(--text-3); }
.dash-error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 0 14px;
  padding: 10px 16px;
  border: 1px solid rgba(217, 83, 79, .32);
  border-radius: var(--r-sm);
  background: rgba(217, 83, 79, .07);
  font-size: 12px;
  color: #e6a5a3;
}

/* ---------- 主指标 ---------- */
.dash-kpis {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  transition: opacity .2s ease;
}
.main-card {
  position: relative;
  padding: 18px 20px 16px;
  overflow: hidden;
}
.main-card::before {
  content: "";
  position: absolute;
  left: 0; right: 0; top: 0;
  height: 1px;
  background: linear-gradient(90deg, transparent, var(--gold-3), transparent);
  opacity: .5;
}
.main-card-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.main-card-label { font-size: 12px; letter-spacing: .1em; color: var(--text-2); }
.main-card-window { font-size: 10.5px; letter-spacing: .05em; color: var(--text-3); }
.main-card-value {
  margin: 14px 0 0;
  font-family: var(--font-serif);
  font-size: clamp(21px, 2.6vw, 28px);
  line-height: 1.1;
  color: var(--gold-4);
}
.main-card-value small {
  margin-left: 4px;
  font-family: var(--font-sans);
  font-size: 11.5px;
  font-weight: 400;
  letter-spacing: .08em;
  color: var(--text-3);
}
.main-card-hint { margin: 9px 0 0; font-size: 11px; color: var(--text-3); letter-spacing: .04em; }
.main-card.is-refund .main-card-value { color: #dfa9a7; }
.main-card.is-refund .main-card-value small { color: var(--text-3); }

/* ---------- 待办 ---------- */
.dash-todos {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  margin-top: 14px;
  transition: opacity .2s ease;
}
.todo {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 9px;
  padding: 16px 18px;
  text-decoration: none;
  color: inherit;
}
.todo::after {
  content: "";
  position: absolute;
  left: 18px; right: 18px; bottom: 0;
  height: 1px;
  background: linear-gradient(90deg, var(--gold-3), transparent);
  opacity: 0;
  transition: opacity .22s ease;
}
.todo:hover::after { opacity: .5; }
.todo-label { font-size: 11.5px; letter-spacing: .1em; color: var(--text-2); }
.todo-value {
  font-family: var(--font-serif);
  font-size: clamp(20px, 2.4vw, 25px);
  line-height: 1.1;
  color: var(--text-1);
}
.todo-value small {
  margin-left: 4px;
  font-family: var(--font-sans);
  font-size: 11px;
  font-weight: 400;
  color: var(--text-3);
}
.todo-hint {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11px;
  color: var(--text-3);
}
.todo-arrow { color: var(--gold-3); transition: transform .2s ease; }
.todo:hover .todo-arrow { transform: translateX(3px); }

.is-loading { opacity: .55; pointer-events: none; }

/* ---------- 今日 + 趋势 ---------- */
.dash-mid {
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 14px;
  margin-top: 14px;
  transition: opacity .2s ease;
}
.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 18px 20px;
}
.panel-title { margin: 0; font-size: 16px; letter-spacing: .06em; }
.panel-sub { margin: 6px 0 0; font-size: 11.5px; line-height: 1.6; color: var(--text-3); }

.today-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px 12px;
  padding: 4px 20px 22px;
}
.today-label { display: block; font-size: 10.5px; letter-spacing: .12em; color: var(--text-3); }
.today-value {
  display: block;
  margin-top: 7px;
  font-family: var(--font-serif);
  font-size: 21px;
  line-height: 1.15;
  color: var(--gold-4);
}

.trend { min-width: 0; }
.trend-head { flex-wrap: wrap; }
.trend-metrics { display: flex; align-items: center; gap: 7px; flex-wrap: wrap; }
.chart-scroll { overflow-x: auto; padding: 0 20px 16px; }
.chart {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  min-height: 178px;
  padding-top: 6px;
  border-top: 1px solid rgba(196, 158, 58, .08);
}
.chart-col {
  flex: 1 0 24px;
  min-width: 24px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
}
.chart-bar-wrap {
  width: 100%;
  height: 140px;
  display: flex;
  align-items: flex-end;
  justify-content: center;
}
.chart-bar {
  width: 100%;
  max-width: 48px;
  min-height: 2px;
  border-radius: 4px 4px 2px 2px;
  background: linear-gradient(180deg, rgba(240, 217, 139, .95), rgba(184, 146, 42, .32));
  box-shadow: 0 -8px 22px rgba(217, 182, 78, .10);
  transition: height .35s ease, filter .2s ease;
}
.chart-col:hover .chart-bar { filter: brightness(1.15); }
.chart-date {
  min-height: 14px;
  font-size: 10px;
  letter-spacing: .02em;
  color: var(--text-3);
  white-space: nowrap;
}
.chart-empty {
  margin: 6px 20px 22px;
  padding: 42px 0;
  text-align: center;
  border: 1px dashed rgba(196, 158, 58, .16);
  border-radius: var(--r-md);
}
.chart-empty-mark { font-size: 28px; opacity: .35; }
.chart-empty p { margin: 10px 0 0; font-size: 11.5px; letter-spacing: .14em; color: var(--text-3); }

/* ---------- 最近订单 ---------- */
.recent { margin-top: 14px; overflow: hidden; transition: opacity .2s ease; }
.recent-all { text-decoration: none; white-space: nowrap; }
.recent-table { border-top: 1px solid var(--line); }
.recent-order-no {
  display: block;
  max-width: 100%;
  padding: 0;
  border: none;
  background: none;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--text-2);
  text-align: left;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  cursor: pointer;
  transition: color .2s ease;
}
.recent-order-no:hover { color: var(--gold-4); }
.recent-merchant {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.recent-product {
  display: block;
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.recent-amount { font-family: var(--font-serif); color: var(--gold-4); }
.recent-empty {
  padding: 54px 0 58px;
  text-align: center;
  border-top: 1px solid var(--line);
}
.recent-empty-mark { font-size: 30px; opacity: .35; }
.recent-empty p { margin: 12px 0 0; font-size: 11.5px; letter-spacing: .16em; color: var(--text-3); }

@media (max-width: 1080px) {
  .dash-kpis, .dash-todos { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .dash-mid { grid-template-columns: 1fr; }
}
@media (max-width: 760px) {
  .dash-head { align-items: stretch; }
  .dash-tools { width: 100%; justify-content: space-between; }
  /* 手机上也保持两列：单列会把看板拉成 2500px 长 */
  .dash-kpis, .dash-todos { gap: 10px; }
  .main-card { padding: 14px 15px 13px; }
  .main-card-value { font-size: 22px; }
  .todo { padding: 13px 15px; gap: 7px; }
  .todo-value { font-size: 20px; }
  .today-grid { gap: 16px 10px; }
}
</style>
