<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { adminApi } from '../api'
import PageState from '../components/PageState.vue'

const route = useRoute()

// 管理端订单已切到全状态索引：10-80 全部可查，这里只做只读展示。
// 10/30/40 也会出现在列表里，详情同样按 orderNo 打开，不单独提供关单/退款操作。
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

const REFUND_STATUS = {
  0: { text: '待退款', cls: 'status-70' },
  1: { text: '已退款', cls: 'status-80' },
  2: { text: '退款失败', cls: 'status-50' },
  3: { text: '退款中', cls: 'status-70' },
  4: { text: '需人工', cls: 'status-50' },
  5: { text: '已人工处理', cls: 'status-60' }
}

const ORDER_STATUS_OPTIONS = [
  { value: '', label: '全部订单状态' },
  ...Object.keys(ORDER_STATUS).map((key) => ({
    value: Number(key),
    label: ORDER_STATUS[key].text
  }))
]

const REFUND_STATUS_OPTIONS = [
  { value: '', label: '全部退款状态' },
  ...Object.keys(REFUND_STATUS).map((key) => ({
    value: Number(key),
    label: REFUND_STATUS[key].text
  }))
]

const REFUND_REASON = {
  USER_CANCEL: '用户申请退款',
  DUPLICATE_PAY: '重复支付退款',
  ORDER_CLOSED: '订单关闭退款'
}

// 支付时间范围默认覆盖整天，避免选完日期漏掉当天凌晨/深夜的订单

const merchantId = ref('')
const merchantOptions = ref([])
const merchantLoading = ref(false)
const status = ref('')
const refundStatus = ref('')
const range = ref([])
const keywordInput = ref('')
const keyword = ref('')
// 关键词常驻在筛选条上；商家/状态/日期收进折叠区，计数让收起时也知道有限制条件
const filtersOpen = ref(false)

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const error = ref('')
let loadSeq = 0
let merchantSeq = 0

const drawer = ref(false)
const detail = ref(null)
const detailLoading = ref(false)
const detailError = ref('')
const activeOrderNo = ref('')
let detailSeq = 0

// 手机/窄平板上 10 列横向滚动会把金额和状态藏起来：换成单列订单卡 + 详情按钮
const narrow = ref(false)
let narrowQuery = null
function syncNarrow(event) {
  narrow.value = event.matches
}

const money = (v) => Number(v || 0).toFixed(2)
const amountText = (v) => (v == null || v === '' ? '—' : '¥' + money(v))
// 表格/抽屉统一到分钟：秒对判断「什么时候下的单」没有帮助
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')

function orderStatusText(value) {
  return ORDER_STATUS[value]?.text || (value == null ? '—' : value)
}

function orderStatusCls(value) {
  return ORDER_STATUS[value]?.cls || ''
}

function refundStatusText(value) {
  return REFUND_STATUS[value]?.text || (value == null ? '—' : value)
}

function refundStatusCls(value) {
  return REFUND_STATUS[value]?.cls || ''
}

function refundReasonText(reason) {
  return reason ? (REFUND_REASON[reason] || reason) : '—'
}

/** 商家筛选取列表里的数字 id；手输时也接受纯数字，其他值给出提示而不是静默忽略 */
function merchantParam() {
  if (merchantId.value === '' || merchantId.value === null || merchantId.value === undefined) {
    return undefined
  }
  const n = Number(merchantId.value)
  return Number.isInteger(n) && n > 0 ? n : undefined
}

const activeFilterCount = computed(() => {
  let n = 0
  if (merchantId.value !== '' && merchantId.value !== null && merchantId.value !== undefined) n += 1
  if (status.value !== '') n += 1
  if (refundStatus.value !== '') n += 1
  const r = Array.isArray(range.value) ? range.value : []
  if (r[0] || r[1]) n += 1
  return n
})

function currentParams() {
  const r = Array.isArray(range.value) ? range.value : []
  return {
    merchantId: merchantParam(),
    status: status.value === '' ? undefined : status.value,
    refundStatus: refundStatus.value === '' ? undefined : refundStatus.value,
    keyword: keyword.value || undefined,
    from: r[0] || undefined,
    to: r[1] || undefined,
    page: page.value,
    size: size.value
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.orders(currentParams())
    if (seq !== loadSeq) return
    list.value = Array.isArray(res?.records) ? res.records : []
    total.value = Number(res?.total || 0)
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '订单加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function searchMerchants(query) {
  const seq = ++merchantSeq
  merchantLoading.value = true
  try {
    const res = await adminApi.adminMerchants({
      keyword: query || undefined,
      page: 1,
      size: 100
    })
    if (seq !== merchantSeq) return
    merchantOptions.value = (res?.records || []).map((m) => ({
      value: m.id,
      label: `${m.name}（#${m.id}）`
    }))
  } catch {
    // 下拉加载失败不影响订单列表；请求层已提示
  } finally {
    if (seq === merchantSeq) merchantLoading.value = false
  }
}

function search() {
  if (merchantId.value !== '' && merchantParam() === undefined) {
    ElMessage.warning('商家请从列表中选择，或直接填写数字 ID')
    return
  }
  keyword.value = keywordInput.value.trim()
  page.value = 1
  load()
}

function reset() {
  merchantId.value = ''
  status.value = ''
  refundStatus.value = ''
  range.value = []
  keywordInput.value = ''
  keyword.value = ''
  page.value = 1
  load()
}

function refresh() {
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

/** 从看板带 keyword 进来时直接按订单号查询 */
function routeKeyword() {
  return typeof route.query.keyword === 'string' ? route.query.keyword.trim() : ''
}

function applyRouteKeyword(value) {
  if (!value || value === keyword.value) return
  keywordInput.value = value
  keyword.value = value
  page.value = 1
  load()
}

watch(() => route.query.keyword, (value) => {
  applyRouteKeyword(typeof value === 'string' ? value.trim() : '')
})

const detailItems = computed(() => {
  const items = Array.isArray(detail.value?.items) ? detail.value.items : []
  if (items.length) return items
  if (!detail.value) return []
  return [{ productTitle: detail.value.productTitle, quantity: detail.value.quantity, legacy: true }]
})

// 原价/优惠只在有值时占位：没有优惠的订单不该出现两个装着破折号的黑框
const amountCells = computed(() => {
  const d = detail.value
  if (!d) return []
  const cells = []
  if (d.originalAmount != null) {
    cells.push({ label: '原价', value: amountText(d.originalAmount), pay: false })
  }
  if (d.discountAmount != null) {
    cells.push({ label: '优惠', value: '−' + amountText(d.discountAmount), pay: false })
  }
  cells.push({ label: '实付', value: amountText(d.payAmount), pay: true })
  return cells
})

// 退款相关的三行只在确有退款时出现，普通订单不再挂 4 行「—」
const hasRefund = computed(() => {
  const d = detail.value
  return !!d && (d.refundStatus != null || d.refundedAt != null || !!d.refundReason)
})

async function loadDetail(orderNo) {
  if (!orderNo) return
  const seq = ++detailSeq
  activeOrderNo.value = orderNo
  detail.value = null
  detailError.value = ''
  detailLoading.value = true
  try {
    const d = await adminApi.orderDetail(orderNo)
    if (seq !== detailSeq) return
    // 连点不同订单时，迟到的旧响应不能覆盖新订单
    if (d?.orderNo && d.orderNo !== orderNo) return
    detail.value = d || null
  } catch (e) {
    if (seq !== detailSeq) return
    detailError.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '订单详情加载失败')
  } finally {
    if (seq === detailSeq) detailLoading.value = false
  }
}

function openDetail(row) {
  if (!row?.orderNo) return
  drawer.value = true
  loadDetail(row.orderNo)
}

function retryDetail() {
  if (activeOrderNo.value) loadDetail(activeOrderNo.value)
}

onMounted(() => {
  if (typeof window !== 'undefined' && window.matchMedia) {
    narrowQuery = window.matchMedia('(max-width: 820px)')
    narrow.value = narrowQuery.matches
    narrowQuery.addEventListener('change', syncNarrow)
  }
  const initial = routeKeyword()
  if (initial) {
    keywordInput.value = initial
    keyword.value = initial
  }
  searchMerchants('')
  load()
})

onBeforeUnmount(() => {
  narrowQuery?.removeEventListener('change', syncNarrow)
})
</script>

<template>
  <div class="page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-title">平台<span class="accent-text">订单</span></h1>
      </div>
      <p v-if="total" class="page-count" aria-label="订单总数">
        <strong>{{ total }}</strong><span>笔订单</span>
      </p>
    </header>

    <div class="filters panel">
      <div class="filter-row">
        <el-input v-model="keywordInput" class="f-keyword" placeholder="订单号 / 套餐关键词"
                  clearable @keyup.enter="search" />
        <button class="btn-primary filter-btn" @click="search">查询</button>
        <button class="btn-ghost filter-toggle" :aria-expanded="filtersOpen"
                aria-controls="order-filter-more" @click="filtersOpen = !filtersOpen">
          筛选<span v-if="activeFilterCount" class="filter-count">{{ activeFilterCount }}</span>
        </button>
        <div class="filter-actions">
          <button class="btn-text" @click="reset">重置</button>
          <button class="btn-text" @click="refresh">刷新</button>
        </div>
      </div>

      <div v-show="filtersOpen" id="order-filter-more" class="filter-row filter-more">
        <el-select v-model="merchantId" class="f-merchant" filterable remote clearable allow-create
                   :remote-method="searchMerchants" :loading="merchantLoading"
                   placeholder="全部商家（可搜索或输入 ID）">
          <el-option v-for="m in merchantOptions" :key="m.value"
                     :label="m.label" :value="m.value" />
        </el-select>

        <el-select v-model="status" class="f-status" placeholder="全部订单状态">
          <el-option v-for="s in ORDER_STATUS_OPTIONS" :key="String(s.value)"
                     :label="s.label" :value="s.value" />
        </el-select>

        <el-select v-model="refundStatus" class="f-status" placeholder="全部退款状态">
          <el-option v-for="s in REFUND_STATUS_OPTIONS" :key="String(s.value)"
                     :label="s.label" :value="s.value" />
        </el-select>

        <div class="f-date">
          <el-date-picker v-model="range" type="daterange" unlink-panels
                          value-format="YYYY-MM-DD"
                          range-separator="至" start-placeholder="支付开始"
                          end-placeholder="支付结束" />
        </div>
      </div>
    </div>

    <p v-if="error && list.length" class="error-bar">
      <span>{{ error }}（列表为上一次结果）</span>
      <button class="btn-text" @click="load">重试</button>
    </p>

    <div v-if="error && !list.length && !loading" class="orders-error panel">
      <span class="state-mark" aria-hidden="true"></span>
      <p class="orders-error-title">订单加载失败</p>
      <p class="orders-error-text">{{ error }}</p>
      <button class="btn-primary" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="没有符合条件的订单">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="订单" min-width="0">
            <template #default="{ row }">
              <div class="order-cell">
                <span class="order-cell-no mono" :title="row.orderNo">{{ row.orderNo }}</span>
                <span class="order-cell-merchant">
                  {{ row.merchantName || '—' }}<span class="dim"> · #{{ row.merchantId }}</span>
                </span>
                <span class="order-cell-meta">
                  <span class="amount">¥{{ money(row.payAmount) }}</span>
                  <span class="status-pill" :class="orderStatusCls(row.orderStatus)">
                    {{ orderStatusText(row.orderStatus) }}
                  </span>
                  <span v-if="row.refundStatus != null" class="dim">
                    退款 {{ refundStatusText(row.refundStatus) }}
                  </span>
                </span>
                <span class="order-cell-product">
                  {{ row.productTitle || '—' }}
                  <span class="qty">× {{ row.quantity ?? '—' }}</span>
                </span>
                <span class="order-cell-sub dim">
                  {{ row.userNickname || '—' }} · {{ fmt(row.paidAt) }}
                </span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="80">
            <template #default="{ row }">
              <button class="btn-text" @click="openDetail(row)">详情</button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="订单号" width="148">
            <template #default="{ row }">
              <span class="mono" :title="row.orderNo">{{ row.orderNo }}</span>
            </template>
          </el-table-column>

          <el-table-column label="商家" width="140">
            <template #default="{ row }">
              <div class="merchant-name" :title="row.merchantName || ''">{{ row.merchantName || '—' }}</div>
              <div class="dim">#{{ row.merchantId }}</div>
            </template>
          </el-table-column>

          <el-table-column label="用户" width="96">
            <template #default="{ row }">
              <div>{{ row.userNickname || '—' }}</div>
              <div class="dim">{{ row.userPhoneMasked || '—' }}</div>
            </template>
          </el-table-column>

          <el-table-column label="套餐" min-width="140">
            <template #default="{ row }">
              <div class="product-cell">
                <span class="product" :title="row.productTitle || ''">{{ row.productTitle || '—' }}</span>
                <span class="qty">× {{ row.quantity ?? '—' }}</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="实付" width="90" align="right">
            <template #default="{ row }">
              <span class="amount">¥{{ money(row.payAmount) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="订单状态" width="124">
            <template #default="{ row }">
              <span class="status-pill" :class="orderStatusCls(row.orderStatus)">
                {{ orderStatusText(row.orderStatus) }}
              </span>
              <span v-if="row.refundStatus != null" class="refund-sub">
                退款 {{ refundStatusText(row.refundStatus) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="支付时间" width="144">
            <template #default="{ row }"><span class="time">{{ fmt(row.paidAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="70" fixed="right">
            <template #default="{ row }">
              <button class="btn-text" @click="openDetail(row)">详情</button>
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

    <el-drawer v-model="drawer" title="订单详情" size="min(500px, 92vw)"
               class="admin-order-drawer">
      <div v-loading="detailLoading" class="drawer-body">
        <div v-if="detailError" class="detail-error">
          <p>{{ detailError }}</p>
          <button class="btn-ghost btn-sm" @click="retryDetail">重试</button>
        </div>

        <template v-else-if="detail">
          <div class="amount-grid" :class="'cols-' + amountCells.length">
            <div v-for="c in amountCells" :key="c.label" class="amount-cell" :class="{ 'is-pay': c.pay }">
              <span class="amount-label">{{ c.label }}</span>
              <strong class="amount-value">{{ c.value }}</strong>
            </div>
          </div>

          <el-descriptions :column="1" border>
            <el-descriptions-item label="订单号">
              <span class="mono">{{ detail.orderNo }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="商家">
              {{ detail.merchantName || '—' }}
              <span v-if="detail.merchantId != null" class="dim">#{{ detail.merchantId }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="用户">
              {{ detail.userNickname || '—' }}
              <span v-if="detail.userPhoneMasked" class="dim">· {{ detail.userPhoneMasked }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="套餐">
              {{ detail.productTitle || '—' }}
              <span class="qty-inline">× {{ detail.quantity ?? '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="订单状态">
              <span class="status-pill" :class="orderStatusCls(detail.orderStatus)">
                {{ orderStatusText(detail.orderStatus) }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="支付时间">{{ fmt(detail.paidAt) }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.verifiedAt" label="核销时间">
              {{ fmt(detail.verifiedAt) }}
            </el-descriptions-item>
            <template v-if="hasRefund">
              <el-descriptions-item label="退款状态">
                <span v-if="detail.refundStatus != null" class="status-pill"
                      :class="refundStatusCls(detail.refundStatus)">
                  {{ refundStatusText(detail.refundStatus) }}
                </span>
                <span v-else class="dim">—</span>
              </el-descriptions-item>
              <el-descriptions-item v-if="detail.refundedAt" label="退款时间">
                {{ fmt(detail.refundedAt) }}
              </el-descriptions-item>
              <el-descriptions-item v-if="detail.refundReason" label="退款原因">
                {{ refundReasonText(detail.refundReason) }}
              </el-descriptions-item>
            </template>
          </el-descriptions>

          <section class="detail-items">
            <h3>菜品明细</h3>
            <ul>
              <li v-for="(it, idx) in detailItems" :key="idx">
                <div class="item-main">
                  <span class="item-name">{{ it.productTitle || '套餐' }}</span>
                  <span v-if="it.legacy" class="item-note">旧订单按套餐显示</span>
                </div>
                <span class="item-qty">
                  <template v-if="!it.legacy && it.price != null">
                    {{ amountText(it.price) }} × {{ it.quantity ?? '—' }}
                  </template>
                  <template v-else>× {{ it.quantity ?? '—' }}</template>
                </span>
                <span v-if="!it.legacy && it.amount != null" class="item-amount">
                  {{ amountText(it.amount) }}
                </span>
              </li>
            </ul>
          </section>
        </template>

        <div v-else-if="!detailLoading" class="detail-empty">
          <span class="state-mark" aria-hidden="true"></span>
          <p>暂无订单详情</p>
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
/* ---------- 页头 ---------- */
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
  flex-wrap: wrap;
  padding: 8px 0 24px;
  border-bottom: 2px solid var(--ink);
}
.page-head-main { min-width: 0; }
.page-title {
  margin: 0;
  font-size: clamp(30px, 4.2vw, 44px);
  line-height: 1.1;
  letter-spacing: -.01em;
}
.page-count {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 0;
  padding-left: 20px;
  border-left: 2px solid var(--ink);
  white-space: nowrap;
}
.page-count strong {
  font-family: var(--font-sans);
  font-size: 32px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.03em;
  font-variant-numeric: tabular-nums;
}
.page-count span { font-size: 13px; color: var(--ink-mute); }

/* ---------- 筛选 ---------- */
.filters {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin: 24px 0 16px;
  padding: 16px;
}
.filter-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}
.f-merchant { flex: 0 0 240px; width: 240px; }
.f-status { flex: 0 0 148px; width: 148px; }
.f-date { flex: 0 0 290px; width: 290px; min-width: 0; }
.f-date :deep(.el-date-editor) { width: 100%; }
.f-keyword { flex: 1 1 220px; max-width: 420px; }
.filter-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
  flex: 0 0 auto;
  flex-wrap: wrap;
}
.filter-actions .btn-text { font-size: 14px; }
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
.filter-btn,
.filter-toggle { height: 40px; padding: 0 20px; }
.filter-toggle[aria-expanded="true"] { background: var(--lime); color: var(--ink); }
.filter-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  margin-left: 7px;
  padding: 0 4px;
  border: 1.5px solid var(--ink);
  background: var(--lime);
  font-size: 12px;
  font-weight: 800;
  line-height: 1;
}
.filter-toggle[aria-expanded="true"] .filter-count { background: #fff; }
.filter-more {
  padding-top: 12px;
  border-top: 1px solid var(--line);
}

/* ---------- 表格 ---------- */
.table-wrap { overflow-x: auto; }
.table-wrap .btn-ghost { white-space: nowrap; }
.table-wrap :deep(.status-pill) { white-space: nowrap; }
.mono {
  display: block;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--ink-soft);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.merchant-name {
  font-family: var(--font-display);
  font-size: 14px;
  line-height: 1.5;
  letter-spacing: .01em;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.product-cell {
  display: flex;
  align-items: baseline;
  gap: 6px;
  min-width: 0;
}
.product {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.qty {
  flex: 0 0 auto;
  font-size: 12px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.time {
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  color: var(--ink-soft);
}
.refund-sub {
  display: block;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--ink-soft);
}
.amount {
  display: block;
  text-align: right;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  color: var(--ink);
}

/* 窄屏订单卡：订单号、商家、金额/状态、套餐/数量、用户/时间压成一列 */
.order-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 4px 0;
}
.order-cell-no { font-size: 12px; line-height: 1.4; }
.order-cell-merchant { font-size: 13px; line-height: 1.5; color: var(--ink-soft); }
.order-cell-product {
  font-size: 13px;
  line-height: 1.5;
  color: var(--ink);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.order-cell-product .qty { margin-left: 6px; }
.order-cell-meta {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 4px;
}
.order-cell-meta .amount { display: inline; font-size: 15px; }
.order-cell-sub { font-size: 12px; line-height: 1.4; }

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
.error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 0 16px;
  padding: 12px 16px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 13px;
  line-height: 1.6;
  color: var(--danger);
}
.orders-error { padding: 48px 24px; text-align: center; }
.orders-error-title { margin: 20px 0 0; font-size: 20px; letter-spacing: .02em; }
.orders-error-text { margin: 8px 0 20px; font-size: 14px; color: var(--ink-mute); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* ---------- 详情抽屉 ---------- */
.drawer-body { min-height: 200px; }
.amount-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 24px;
}
.amount-grid.cols-1 { grid-template-columns: minmax(0, 1fr); }
.amount-grid.cols-2 { grid-template-columns: repeat(2, minmax(0, 1fr)); }
.amount-cell {
  min-width: 0;
  padding: 16px;
  border: 2px solid var(--ink);
  background: #fff;
}
.amount-cell.is-pay { background: var(--ink); border-color: var(--ink); }
.amount-label {
  display: block;
  font-size: 12px;
  letter-spacing: .06em;
  color: var(--ink-mute);
}
.amount-cell.is-pay .amount-label { color: rgba(255, 255, 255, .62); }
.amount-value {
  display: block;
  margin-top: 8px;
  font-family: var(--font-sans);
  font-size: 20px;
  font-weight: 800;
  line-height: 1.15;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.amount-cell.is-pay .amount-value { color: var(--lime); }

.drawer-body :deep(.el-descriptions__label) {
  width: 96px;
  color: var(--ink-mute) !important;
  font-weight: 600;
}
.drawer-body :deep(.el-descriptions__content) {
  color: var(--ink) !important;
  font-size: 14px;
}
.drawer-body :deep(.el-descriptions__cell) { border-color: var(--line) !important; }

.detail-items {
  margin-top: 24px;
  padding: 16px 20px;
  border: 2px solid var(--ink);
}
.detail-items h3 {
  margin: 0 0 12px;
  font-size: 16px;
  font-weight: 700;
  letter-spacing: .02em;
}
.detail-items ul { list-style: none; margin: 0; padding: 0; }
.detail-items li {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 12px 0;
  border-bottom: 1px solid var(--line);
  font-size: 14px;
}
.detail-items li:last-child { border-bottom: none; }
.item-main {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
  flex: 1;
}
.item-name { color: var(--ink); line-height: 1.6; word-break: break-word; }
.item-note { color: var(--ink-mute); font-size: 12px; }
.item-qty { color: var(--ink-soft); white-space: nowrap; font-variant-numeric: tabular-nums; }
.item-amount {
  min-width: 80px;
  text-align: right;
  color: var(--ink);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.qty-inline { margin-left: 8px; font-size: 13px; color: var(--ink-mute); font-variant-numeric: tabular-nums; }

.detail-error { padding: 40px 0; text-align: center; }
.detail-error p { margin: 0 0 16px; font-size: 14px; color: var(--danger); }
.detail-empty { padding: 48px 0; text-align: center; }
.detail-empty p { margin: 16px 0 0; font-size: 13px; letter-spacing: .04em; color: var(--ink-mute); }

/* ---------- 响应式 ---------- */
@media (max-width: 900px) {
  .f-merchant, .f-status, .f-date { flex: 1 1 100%; width: 100%; }
  .f-keyword { flex: 1 1 100%; max-width: none; }
  .filter-actions { margin-left: 0; }
  .filter-btn,
  .filter-toggle { flex: 1 1 0; padding: 0 12px; }
  .page-head { align-items: flex-start; gap: 16px; padding-top: 0; }
  .page-count { padding-left: 0; border-left: 0; }
}
@media (max-width: 560px) {
  .amount-grid,
  .amount-grid.cols-2,
  .amount-grid.cols-3 { grid-template-columns: 1fr; }
}
</style>

<!-- 抽屉被 teleport 到 body，根节点样式不能走 scoped -->
<style>
.admin-order-drawer { background: #fff; }
.admin-order-drawer .el-drawer__header {
  margin: 0;
  padding: 20px 24px;
  border-bottom: 2px solid var(--ink);
}
.admin-order-drawer .el-drawer__title {
  font-family: var(--font-display);
  font-size: 22px;
  font-weight: 700;
  color: var(--ink);
}
.admin-order-drawer .el-drawer__close-btn,
.admin-order-drawer .el-drawer__headerbtn { color: var(--ink); }
.admin-order-drawer .el-drawer__body { padding: 24px; }
</style>
