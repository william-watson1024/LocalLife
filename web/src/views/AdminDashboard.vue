<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { adminApi } from '../api'

const router = useRouter()

const DAYS = [
  { value: 7, label: '近 7 天' },
  { value: 30, label: '近 30 天' }
]

// 三组趋势指标共用同一份 trend 数据，用分段按钮切换展示，不引入图表库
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
    raw: count(totals.value.gmv),
    hint: `已支付 ${count(totals.value.paidOrders)} 笔`
  },
  {
    key: 'paid',
    label: '已支付订单',
    value: count(totals.value.paidOrders),
    raw: count(totals.value.paidOrders),
    unit: '笔',
    hint: `退款单 ${count(totals.value.refundOrders)} 笔`
  },
  {
    key: 'verified',
    label: '已核销',
    value: count(totals.value.verifiedOrders),
    raw: count(totals.value.verifiedOrders),
    unit: '笔',
    hint: `核销金额 ¥${money(totals.value.verifiedAmount)}`
  },
  {
    key: 'refund',
    label: '退款金额',
    value: '¥' + money(totals.value.refundAmount),
    raw: count(totals.value.refundAmount),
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
  { label: '今日 GMV', value: '¥' + money(today.value.gmv), raw: count(today.value.gmv) },
  { label: '今日支付', value: count(today.value.paidOrders) + ' 笔', raw: count(today.value.paidOrders) },
  { label: '今日核销', value: count(today.value.verifiedOrders) + ' 笔', raw: count(today.value.verifiedOrders) },
  { label: '今日退款', value: '¥' + money(today.value.refundAmount), raw: count(today.value.refundAmount) }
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

function isPeak(row) {
  return trendMax.value > 0 && metricValue(row) === trendMax.value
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
    <header class="dash-head">
      <div class="dash-head-main">
        <h1 class="page-title">运营<span class="accent-text">看板</span></h1>
        <p class="page-desc">
          平台经营概览与待办入口。金额与订单按所选窗口统计，今日摘要从 00:00 起算。
        </p>
        <p class="dash-scope">
          <span v-if="data">
            平台商家 <strong>{{ count(totals.merchants) }}</strong> 位
            <span class="dash-scope-sep" aria-hidden="true">·</span>
            注册用户 <strong>{{ count(totals.users) }}</strong> 位
          </span>
          <span v-else-if="!error">数据加载中…</span>
          <span v-else>看板加载失败</span>
        </p>
      </div>

      <div class="dash-tools">
        <div class="seg" role="group" aria-label="统计窗口">
          <button v-for="d in DAYS" :key="d.value" type="button" class="seg-btn"
                  :class="{ on: days === d.value }" @click="pickDays(d.value)">{{ d.label }}</button>
        </div>
        <button class="btn-ghost dash-refresh" :disabled="loading" @click="load">
          {{ loading ? '刷新中…' : '刷新' }}
        </button>
      </div>
    </header>

    <div v-if="!data && loading" class="dash-loading panel">
      <el-skeleton :rows="8" animated />
    </div>

    <div v-else-if="!data" class="dash-error panel">
      <span class="state-mark" aria-hidden="true"></span>
      <p class="dash-error-title">看板加载失败</p>
      <p class="dash-error-text">{{ error || '暂时没有拿到看板数据' }}</p>
      <button class="btn-primary" :disabled="loading" @click="load">
        {{ loading ? '重试中…' : '重试' }}
      </button>
    </div>

    <template v-else>
      <p v-if="error" class="error-bar">
        <span>{{ error }}</span>
        <button class="btn-text" @click="load">重试</button>
      </p>

      <section class="dash-kpis" :class="{ 'is-loading': loading }" aria-label="核心指标">
        <article v-for="c in mainCards" :key="c.key" class="kpi panel">
          <div class="kpi-top">
            <span class="kpi-label">{{ c.label }}</span>
            <span class="kpi-window">近 {{ days }} 天</span>
          </div>
          <p class="kpi-value" :class="{ 'is-zero': !c.raw }">{{ c.value }}<small v-if="c.unit">{{ c.unit }}</small></p>
          <p class="kpi-hint">{{ c.hint }}</p>
        </article>
      </section>

      <section class="dash-todos" :class="{ 'is-loading': loading }" aria-label="待办">
        <router-link v-for="t in todos" :key="t.key" :to="t.to" class="todo panel">
          <span class="todo-label">{{ t.label }}</span>
          <strong class="todo-value">
            {{ t.value }}<small v-if="t.unit">{{ t.unit }}</small>
          </strong>
          <span class="todo-hint">{{ t.hint }} <span class="todo-arrow" aria-hidden="true">→</span></span>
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
              <strong class="today-value" :class="{ 'is-zero': !item.raw }">{{ item.value }}</strong>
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
            <div class="seg seg-sm" role="group" aria-label="趋势指标">
              <button v-for="m in METRICS" :key="m.key" type="button" class="seg-btn"
                      :class="{ on: metric === m.key }" @click="metric = m.key">{{ m.label }}</button>
            </div>
          </div>

          <div v-if="!trendHasData" class="chart-empty">
            <span class="state-mark" aria-hidden="true"></span>
            <p>{{ trend.length ? '该指标在所选区间没有数据' : '暂无趋势数据' }}</p>
          </div>

          <div v-else class="chart-scroll">
            <div class="chart">
              <div v-for="(row, index) in trend" :key="row.date || index" class="chart-col">
                <div class="chart-bar-wrap">
                  <div class="chart-bar" :class="{ 'is-peak': isPeak(row) }"
                       :style="{ height: barHeight(row) }" :title="barTitle(row)"></div>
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
            <el-table-column :label="narrow ? '订单' : '订单号'" :min-width="narrow ? 154 : 200">
              <template #default="{ row }">
                <button class="recent-order-no" type="button" :title="row.orderNo"
                        @click="openOrder(row.orderNo)">
                  {{ row.orderNo }}
                </button>
                <!-- 手机上商家并进订单列换行显示，省出一列让实付/状态不被裁掉 -->
                <span v-if="narrow" class="recent-merchant-mob">{{ row.merchantName || '—' }}</span>
              </template>
            </el-table-column>

            <el-table-column v-if="!narrow" label="商家" min-width="130">
              <template #default="{ row }">
                <span class="recent-merchant">{{ row.merchantName || '—' }}</span>
              </template>
            </el-table-column>

            <el-table-column v-if="!narrow" label="套餐" min-width="180">
              <template #default="{ row }">
                <span class="recent-product">{{ row.productTitle || '—' }}</span>
              </template>
            </el-table-column>

            <el-table-column label="实付" :width="narrow ? 84 : 110" align="right">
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
          <span class="state-mark" aria-hidden="true"></span>
          <p>暂无最近订单</p>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
/* ---------- 页头 ---------- */
.dash-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
  flex-wrap: wrap;
  padding: 8px 0 24px;
  border-bottom: 2px solid var(--ink);
}
.dash-head-main { min-width: 0; }
.page-title {
  margin: 0;
  font-size: clamp(30px, 4.2vw, 44px);
  line-height: 1.1;
  letter-spacing: -.01em;
}
.page-desc {
  max-width: 760px;
  margin: 12px 0 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
}
.dash-scope {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin: 16px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--ink-mute);
}
.dash-scope strong {
  color: var(--ink);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.dash-scope-sep { color: var(--line-2); }
.dash-tools { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.dash-refresh[disabled] { opacity: .45; cursor: not-allowed; }

/* ---------- 分段按钮 ---------- */
.seg {
  display: inline-flex;
  border: 2px solid var(--ink);
  background: #fff;
}
.seg-btn {
  padding: 8px 16px;
  border: 0;
  border-right: 2px solid var(--ink);
  background: #fff;
  font-family: var(--font-sans);
  font-size: 14px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--ink-soft);
  cursor: pointer;
  transition: background .16s ease, color .16s ease;
}
.seg-btn:last-child { border-right: 0; }
.seg-btn:hover { background: var(--ink-3); }
.seg-btn.on { background: var(--ink); color: var(--lime); font-weight: 700; }
.seg-btn:focus-visible { outline-offset: -4px; }
.seg-sm .seg-btn { padding: 4px 12px; font-size: 13px; }

/* ---------- 状态 / 错误 ---------- */
.state-mark {
  display: block;
  width: 16px;
  height: 16px;
  margin: 0 auto;
  transform: rotate(45deg);
  border: 2px solid var(--ink);
  background: var(--lime);
}
.dash-loading { padding: 28px; margin-top: 24px; }
.dash-error {
  margin-top: 24px;
  padding: 48px 24px;
  text-align: center;
}
.dash-error-title {
  margin: 20px 0 0;
  font-size: 20px;
  letter-spacing: .02em;
}
.dash-error-text { margin: 8px 0 20px; font-size: 14px; color: var(--ink-mute); }
.error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 16px 0 0;
  padding: 12px 16px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 13px;
  line-height: 1.6;
  color: var(--danger);
}

/* ---------- 主指标：荧光绿底条 + 大号数字 ---------- */
.dash-kpis {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
  margin-top: 24px;
  transition: opacity .2s ease;
}
.kpi {
  display: flex;
  flex-direction: column;
  min-width: 0;
  padding: 20px 20px 16px;
}
.kpi-top {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}
.kpi-label { font-size: 13px; font-weight: 700; letter-spacing: .06em; }
.kpi-window { font-size: 12px; color: var(--ink-mute); white-space: nowrap; }
.kpi-value {
  width: fit-content;
  max-width: 100%;
  margin: 20px 0 0;
  padding: 4px 8px;
  background: var(--lime);
  font-family: var(--font-sans);
  font-size: clamp(26px, 3.2vw, 40px);
  font-weight: 800;
  line-height: 1.05;
  letter-spacing: -.03em;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.kpi-value small {
  margin-left: 4px;
  font-size: 14px;
  font-weight: 700;
  letter-spacing: 0;
}
/* 0 值不用荧光绿：没有发生额/笔数时去掉绿块，让绿色只留给真实数据 */
.kpi-value.is-zero {
  padding: 4px 8px;
  background: transparent;
  color: var(--ink-mute);
}
.kpi-hint {
  margin: 16px 0 0;
  padding-top: 16px;
  border-top: 1.5px solid var(--line);
  font-size: 12px;
  line-height: 1.6;
  color: var(--ink-mute);
}

/* ---------- 待办 ---------- */
.dash-todos {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
  margin-top: 16px;
  transition: opacity .2s ease;
}
.todo {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 16px;
  border-left-width: 8px;
  text-decoration: none;
  color: inherit;
  transition: background .16s ease, border-color .16s ease;
}
.todo:hover { background: var(--ink-3); border-left-color: var(--lime); }
.todo-label { font-size: 13px; font-weight: 700; letter-spacing: .06em; color: var(--ink-soft); }
.todo-value {
  font-family: var(--font-sans);
  font-size: clamp(24px, 2.6vw, 32px);
  font-weight: 800;
  line-height: 1.05;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
}
.todo-value small {
  margin-left: 4px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 0;
  color: var(--ink-mute);
}
.todo-hint {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--line);
  font-size: 12px;
  line-height: 1.6;
  color: var(--ink-mute);
}
.todo-arrow { color: var(--ink); font-weight: 700; transition: transform .16s ease; }
.todo:hover .todo-arrow { transform: translateX(4px); }

.is-loading { opacity: .5; pointer-events: none; }

/* ---------- 今日 + 趋势 ---------- */
.dash-mid {
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 16px;
  margin-top: 16px;
  transition: opacity .2s ease;
}
.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 20px 24px;
  border-bottom: 1.5px solid var(--line);
}
.panel-title { margin: 0; font-size: 20px; letter-spacing: .01em; }
.panel-sub { margin: 8px 0 0; font-size: 13px; line-height: 1.7; color: var(--ink-mute); }

.today { background: var(--ink); color: #fff; }
.today .panel-head { border-bottom-color: rgba(255, 255, 255, .2); }
.today .panel-title { color: #fff; }
.today .panel-sub { color: rgba(255, 255, 255, .6); }
.today-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20px 16px;
  padding: 20px 24px 24px;
}
.today-label {
  display: block;
  font-size: 12px;
  letter-spacing: .06em;
  color: rgba(255, 255, 255, .55);
}
.today-value {
  display: block;
  margin-top: 8px;
  font-family: var(--font-sans);
  font-size: clamp(22px, 2.2vw, 28px);
  font-weight: 800;
  line-height: 1.1;
  letter-spacing: -.02em;
  color: var(--lime);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.today-value.is-zero { color: rgba(255, 255, 255, .45); }

.trend { min-width: 0; }
.trend-head { flex-wrap: wrap; }
.chart-scroll { overflow-x: auto; padding: 24px 24px 20px; }
.chart {
  position: relative;
  display: flex;
  align-items: flex-end;
  gap: 8px;
  min-height: 182px;
  padding-top: 8px;
}
/* 柱子的统一基线，压在日期标签上方 */
.chart::after {
  content: "";
  position: absolute;
  left: 0;
  right: 0;
  bottom: 24px;
  height: 2px;
  background: var(--ink);
  pointer-events: none;
}
.chart-col {
  flex: 1 0 24px;
  min-width: 24px;
  display: flex;
  flex-direction: column;
  align-items: center;
}
.chart-bar-wrap {
  width: 100%;
  height: 150px;
  display: flex;
  align-items: flex-end;
  justify-content: center;
}
.chart-bar {
  width: 100%;
  max-width: 48px;
  min-height: 2px;
  background: var(--ink);
  transition: height .3s ease, background .16s ease, box-shadow .16s ease;
}
.chart-bar.is-peak {
  background: var(--lime);
  box-shadow: inset 0 0 0 2px var(--ink);
}
.chart-col:hover .chart-bar:not(.is-peak) {
  background: var(--lime);
  box-shadow: inset 0 0 0 2px var(--ink);
}
.chart-date {
  min-height: 16px;
  margin-top: 8px;
  font-size: 11px;
  letter-spacing: .02em;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.chart-empty {
  margin: 24px;
  padding: 40px 16px;
  text-align: center;
  border: 1.5px dashed var(--line-2);
}
.chart-empty p { margin: 16px 0 0; font-size: 13px; letter-spacing: .04em; color: var(--ink-mute); }

/* ---------- 最近订单 ---------- */
.recent { margin-top: 16px; overflow: hidden; transition: opacity .2s ease; }
.recent-all { text-decoration: none; white-space: nowrap; }
.recent-table { padding: 0; }
.recent-order-no {
  display: block;
  max-width: 100%;
  margin: -4px -8px;
  padding: 4px 8px;
  border: none;
  background: none;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 13px;
  letter-spacing: .02em;
  color: var(--ink-soft);
  text-align: left;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  cursor: pointer;
  transition: color .16s ease, background .16s ease;
}
.recent-order-no:hover { color: var(--ink); background: var(--lime); }
.recent-merchant-mob {
  display: block;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--ink-mute);
  white-space: normal;
}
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
.recent-amount {
  display: block;
  text-align: right;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.recent-empty { padding: 48px 24px; text-align: center; }
.recent-empty p { margin: 16px 0 0; font-size: 13px; letter-spacing: .04em; color: var(--ink-mute); }

/* ---------- 响应式 ---------- */
@media (max-width: 1080px) {
  .dash-kpis, .dash-todos { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 900px) {
  .dash-mid { grid-template-columns: 1fr; }
}
@media (max-width: 760px) {
  .dash-head { align-items: stretch; gap: 20px; padding-top: 0; }
  .dash-tools { width: 100%; justify-content: space-between; }
  .dash-kpis, .dash-todos { gap: 12px; }
  .kpi { padding: 16px; }
  .kpi-value { margin-top: 16px; padding: 4px 8px; }
  .kpi-hint { margin-top: 12px; padding-top: 12px; }
  .todo { padding: 16px 16px 16px 12px; border-left-width: 8px; gap: 8px; }
  .panel-head { padding: 16px 16px; }
  .today-grid { padding: 16px 16px 20px; gap: 16px 12px; }
  .chart-scroll { padding: 20px 16px 16px; }
  .chart-empty { margin: 16px; }
  .recent-empty { padding: 40px 16px; }
}
</style>
