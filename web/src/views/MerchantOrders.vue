<script setup>
import { computed, onMounted, ref } from 'vue'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import { usePagedList } from '../composables/usePagedList'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)

const TABS = [
  { key: 'all', label: '全部' },
  { key: 'paid', label: '已支付待核销', status: 20 },
  { key: 'verified', label: '已核销', status: 60 },
  { key: 'refunding', label: '退款中', status: 70 },
  { key: 'refunded', label: '已退款', status: 80 },
  { key: 'after-sales', label: '售后', afterSales: true }
]
const tab = ref('all')
const currentTab = computed(() => TABS.find(t => t.key === tab.value) || TABS[0])

// 搜索条件分两份：输入框实时值 keywordInput，已提交值 keyword。
// usePagedList 的 fetcher 只能读已提交值，否则「改词后点加载更多」会拿旧列表接新条件的第 2 页。
const keywordInput = ref('')
const keyword = ref('')

const { list, total, hasMore, loading, loadingMore, load } = usePagedList(
  (page, size) => merchantApi.orders({
    page,
    size,
    status: currentTab.value.status,
    afterSales: currentTab.value.afterSales,
    keyword: keyword.value || undefined
  }),
  10
)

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
  0: '待退款',
  1: '已退款',
  2: '退款失败',
  3: '退款中',
  4: '需人工',
  5: '已人工处理'
}

const REFUND_REASON = {
  USER_CANCEL: '用户申请退款',
  DUPLICATE_PAY: '重复支付退款',
  ORDER_CLOSED: '订单关闭退款'
}

const drawer = ref(false)
const detail = ref(null)
const detailLoading = ref(false)
let detailSeq = 0

/** 多菜品订单的明细；旧单 items 为空时回退成「套餐 × 数量」一行 */
const detailItemRows = computed(() => {
  const items = Array.isArray(detail.value?.items) ? detail.value.items : []
  if (items.length) return items
  if (!detail.value) return []
  return [{ productTitle: detail.value.productTitle, quantity: detail.value.quantity, legacy: true }]
})

const emptyText = computed(() => (tab.value === 'after-sales' ? '暂无售后记录' : '暂无订单'))

function pickTab(key) {
  if (tab.value === key) return
  tab.value = key
  load(true)
}

function search() {
  const next = keywordInput.value.trim()
  if (next !== keyword.value) keyword.value = next
  load(true)
}

function clearKeyword() {
  keywordInput.value = ''
  if (!keyword.value) return
  keyword.value = ''
  load(true)
}

// 时间统一到分钟：列表和详情里都精确到秒没有决策价值，反而把行撑宽
function fmt(t) {
  return t ? String(t).replace('T', ' ').slice(0, 16) : '—'
}

function amountText(v) {
  return v == null ? '—' : `¥${Number(v).toFixed(2)}`
}

function orderStatusText(row) {
  return ORDER_STATUS[row.orderStatus]?.text || (row.orderStatus == null ? '—' : row.orderStatus)
}

function orderStatusCls(row) {
  return ORDER_STATUS[row.orderStatus]?.cls || ''
}

function refundStatusText(row) {
  return row.refundStatus == null
    ? '—'
    : (REFUND_STATUS[row.refundStatus] || row.refundStatus)
}

function refundStatusCls(row) {
  if (row.refundStatus === 5) return 'status-60'
  if (row.refundStatus === 1) return 'status-80'
  if (row.refundStatus === 2 || row.refundStatus === 4) return 'status-50'
  return 'status-70'
}

function refundReasonText(reason) {
  return reason ? (REFUND_REASON[reason] || reason) : '—'
}

async function openDetail(row) {
  // 快速连点不同订单时响应顺序不一定等于点击顺序：序号 + orderNo 双重校验
  const seq = ++detailSeq
  detail.value = null
  detailLoading.value = true
  drawer.value = true
  try {
    const d = await merchantApi.order(row.orderNo)
    if (seq !== detailSeq || d.orderNo !== row.orderNo) return
    detail.value = d
  } catch {
    if (seq === detailSeq) drawer.value = false
  } finally {
    if (seq === detailSeq) detailLoading.value = false
  }
}

onMounted(() => {
  if (loggedIn.value) load(true)
})
</script>

<template>
  <MerchantShell wide>
    <MerchantLogin v-if="!loggedIn" @success="load(true)" />

    <template v-else>
      <header class="mo-head">
        <p class="eyebrow">共 {{ total }} 笔</p>
        <h1 class="mo-title">店铺订单</h1>
      </header>

      <div class="mo-toolbar">
        <div class="mo-tabs" role="group" aria-label="订单筛选">
          <button v-for="t in TABS" :key="t.key" type="button" class="chip"
                  :class="{ 'chip-plain': tab !== t.key }"
                  :aria-pressed="tab === t.key"
                  @click="pickTab(t.key)">{{ t.label }}</button>
        </div>
        <div class="mo-search">
          <el-input v-model="keywordInput" placeholder="订单号 / 套餐名" clearable
                    @keyup.enter="search" @clear="clearKeyword" />
          <button type="button" class="btn-primary" @click="search">搜索</button>
          <button type="button" class="btn-ghost" @click="load(true)">刷新</button>
        </div>
      </div>

      <PageState :loading="loading" :empty="!list.length" :empty-text="emptyText">
        <div class="mo-table-wrap">
          <table class="mo-table">
            <thead>
              <tr>
                <th>订单号</th>
                <th>套餐</th>
                <th class="mo-align-right">数量</th>
                <th class="mo-align-right">实付</th>
                <th>状态</th>
                <th>支付时间</th>
                <th class="mo-align-right">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in list" :key="row.orderNo">
                <td class="mo-c-no"><span class="mo-no">{{ row.orderNo }}</span></td>
                <td class="mo-c-product">
                  <div class="mo-product">{{ row.productTitle }}</div>
                  <span class="mo-qty-inline">× {{ row.quantity }}</span>
                </td>
                <td class="mo-align-right mo-c-qty"><span class="mo-num">× {{ row.quantity }}</span></td>
                <td class="mo-align-right mo-c-amount">
                  <span class="mo-amount">{{ amountText(row.payAmount) }}</span>
                </td>
                <td class="mo-c-status">
                  <span class="status-pill" :class="orderStatusCls(row)">
                    {{ orderStatusText(row) }}
                  </span>
                  <span v-if="row.refundStatus != null" class="status-pill"
                        :class="refundStatusCls(row)">{{ refundStatusText(row) }}</span>
                </td>
                <td class="mo-c-time"><span class="mo-time">{{ fmt(row.paidAt) }}</span></td>
                <td class="mo-align-right mo-c-op">
                  <button type="button" class="btn-text mo-view" @click="openDetail(row)">查看</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="hasMore" class="mo-more">
          <button type="button" class="btn-ghost" :disabled="loadingMore" @click="load(false)">
            {{ loadingMore ? '加载中…' : `加载更多（共 ${total} 笔）` }}
          </button>
        </div>
      </PageState>

      <el-drawer v-model="drawer" title="订单详情" size="min(460px, 92vw)">
        <div v-loading="detailLoading" class="mo-detail-body">
          <el-descriptions v-if="detail" :column="1" border label-width="88px" class="mo-desc">
            <el-descriptions-item label="订单号">{{ detail.orderNo }}</el-descriptions-item>
            <el-descriptions-item label="套餐">{{ detail.productTitle }}</el-descriptions-item>
            <el-descriptions-item label="数量">{{ detail.quantity }}</el-descriptions-item>
            <el-descriptions-item label="原价">{{ amountText(detail.originalAmount) }}</el-descriptions-item>
            <el-descriptions-item label="优惠">
              {{ detail.discountAmount == null ? '—' : `−${amountText(detail.discountAmount)}` }}
            </el-descriptions-item>
            <el-descriptions-item label="实付">
              <span class="mo-detail-amount">{{ amountText(detail.payAmount) }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="订单状态">
              <span class="status-pill" :class="ORDER_STATUS[detail.orderStatus]?.cls || ''">
                {{ ORDER_STATUS[detail.orderStatus]?.text || detail.orderStatus }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="下单时间">{{ fmt(detail.createdAt) }}</el-descriptions-item>
            <el-descriptions-item label="支付时间">{{ fmt(detail.paidAt) }}</el-descriptions-item>
            <el-descriptions-item label="核销时间">{{ fmt(detail.verifiedAt) }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.refundStatus != null" label="退款状态">
              <span class="status-pill" :class="refundStatusCls(detail)">
                {{ REFUND_STATUS[detail.refundStatus] || detail.refundStatus }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.refundReason" label="退款原因">
              {{ refundReasonText(detail.refundReason) }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.refundStatus === 5" label="退款说明">
              已转人工处理，具体到账结果以平台线下核对为准
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.refundedAt" label="退款时间">
              {{ fmt(detail.refundedAt) }}
            </el-descriptions-item>
          </el-descriptions>

          <section v-if="detail" class="mo-items">
            <h3>菜品明细</h3>
            <ul>
              <li v-for="(it, idx) in detailItemRows" :key="idx">
                <div class="mo-item-main">
                  <span class="mo-item-name">{{ it.productTitle || '套餐' }}</span>
                  <span v-if="it.legacy" class="mo-item-note">旧订单按套餐显示</span>
                </div>
                <span class="mo-item-qty">
                  <template v-if="!it.legacy && it.price != null">
                    {{ amountText(it.price) }} × {{ it.quantity ?? '—' }}
                  </template>
                  <template v-else>× {{ it.quantity ?? '—' }}</template>
                </span>
                <span v-if="!it.legacy && it.amount != null" class="mo-item-amount">
                  {{ amountText(it.amount) }}
                </span>
              </li>
            </ul>
          </section>
        </div>
      </el-drawer>
    </template>
  </MerchantShell>
</template>

<style scoped>
.mo-head { padding: 8px 0 0; }
.mo-title {
  margin: 16px 0 0;
  font-size: clamp(32px, 4.4vw, 44px);
  line-height: 1.12;
  letter-spacing: .02em;
}

/* ---------- 筛选区 ---------- */
.mo-toolbar {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-top: 24px;
}
.mo-tabs { display: flex; gap: 8px; flex-wrap: wrap; }
.mo-tabs .chip {
  font-family: var(--font-sans);
  line-height: 1.4;
  cursor: pointer;
  user-select: none;
}
.mo-search { display: flex; align-items: center; gap: 8px; }
.mo-search .el-input { width: 240px; }
.mo-search :deep(.el-input__wrapper) { min-height: 40px; }
.mo-search :deep(.el-input__inner) { font-size: 14px; }

/* ---------- 订单表 ---------- */
.mo-table-wrap {
  margin-top: 16px;
  overflow-x: auto;
  border: 2px solid var(--ink);
  background: #fff;
}
.mo-table { width: 100%; min-width: 880px; border-collapse: collapse; }
.mo-table th {
  padding: 12px;
  text-align: left;
  font-size: 13px;
  font-weight: 700;
  line-height: 1.5;
  letter-spacing: .04em;
  color: var(--ink-soft);
  background: var(--ink-3);
  border-bottom: 2px solid var(--ink);
  white-space: nowrap;
}
.mo-table td {
  padding: 16px 12px;
  vertical-align: middle;
  border-bottom: 1px solid var(--line);
  font-size: 14px;
  line-height: 1.6;
  color: var(--ink);
}
.mo-table tr:last-child td { border-bottom: none; }
.mo-table tbody tr:hover { background: rgba(217, 255, 74, .22); }
.mo-align-right { text-align: right; }
.mo-table .status-pill { white-space: nowrap; }
/* 合并进状态列的第二个 pill：退款状态只在有退款时出现，不再单占一列 */
.mo-c-status { white-space: nowrap; }
.mo-c-status .status-pill + .status-pill { margin-left: 6px; }

.mo-no {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: 0;
  color: var(--ink-soft);
  white-space: nowrap;
}
.mo-product {
  max-width: 220px;
  font-weight: 600;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
/* 数量并入套餐行只在窄屏显示，桌面端仍占独立一列 */
.mo-qty-inline { display: none; }
.mo-num { color: var(--ink-soft); white-space: nowrap; font-variant-numeric: tabular-nums; }
.mo-amount {
  font-size: 17px;
  font-weight: 800;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
  color: var(--ink);
  white-space: nowrap;
}
.mo-time {
  font-size: 14px;
  line-height: 1.6;
  color: var(--ink-soft);
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
.mo-view { padding: 4px 8px; font-size: 14px; }
.mo-more { text-align: center; margin-top: 24px; }

/* ---------- 详情抽屉 ---------- */
.mo-detail-body { min-height: 120px; }
/* 描边对齐海报体系：内部 1px 细线，不要 Element 默认更浅的 lighter */
.mo-desc { --el-descriptions-table-border: 1px solid var(--line); }
.mo-detail-amount {
  font-size: 22px;
  font-weight: 800;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
}
/* 抽屉很窄时描述表的标签列会被压成两行（「下单/时间」），锁成单行让值列让位 */
:deep(.el-descriptions__label) { white-space: nowrap; font-weight: 700; }
:deep(.el-descriptions__content) { overflow-wrap: anywhere; }

.mo-items {
  margin-top: 24px;
  border: 2px solid var(--ink);
  padding: 16px;
}
.mo-items h3 {
  margin: 0 0 8px;
  font-size: 16px;
  font-weight: 700;
  letter-spacing: .04em;
  color: var(--ink);
}
.mo-items ul { list-style: none; margin: 0; padding: 0; }
.mo-items li {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 8px 0;
  border-bottom: 1px solid var(--line);
  font-size: 14px;
  line-height: 1.7;
}
.mo-items li:last-child { border-bottom: none; }
.mo-item-main {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
  flex: 1;
}
.mo-item-name { color: var(--ink); word-break: break-word; }
.mo-item-note { color: var(--ink-mute); font-size: 12px; }
.mo-item-qty { color: var(--ink-soft); white-space: nowrap; font-variant-numeric: tabular-nums; }
.mo-item-amount {
  min-width: 80px;
  text-align: right;
  color: var(--ink);
  font-size: 15px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

/* ---------- 窄屏：表格转卡片，套餐 + 实付打头，订单号降到末行 ---------- */
@media (max-width: 1019px) {
  .mo-toolbar { flex-direction: column; align-items: stretch; }
  .mo-search { width: 100%; flex-wrap: wrap; }
  .mo-search .el-input { flex: 1 1 160px; width: auto; min-width: 0; }
  .mo-search .btn-primary,
  .mo-search .btn-ghost { flex: 0 0 auto; }

  .mo-table-wrap { overflow: visible; }
  .mo-table { min-width: 0; display: block; }
  .mo-table thead { display: none; }
  .mo-table tbody { display: block; }
  .mo-table tr {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    grid-template-areas:
      "product amount"
      "status  status"
      "time    time"
      "no      op";
    gap: 8px 12px;
    padding: 14px 16px;
    border-bottom: 2px solid var(--ink);
  }
  .mo-table tr:last-child { border-bottom: none; }
  .mo-table td {
    display: block;
    padding: 0;
    border: none;
    text-align: left;
  }
  .mo-c-product { grid-area: product; }
  .mo-c-amount { grid-area: amount; }
  .mo-c-status { grid-area: status; }
  .mo-c-time { grid-area: time; }
  .mo-c-no { grid-area: no; }
  .mo-c-op { grid-area: op; text-align: right; }
  /* 单元格的 display 会被上面的 .mo-table td 覆盖，必须带 .mo-table 提一级 */
  .mo-table td.mo-c-qty { display: none; }
  .mo-table td.mo-c-product {
    display: flex;
    align-items: baseline;
    flex-wrap: wrap;
    gap: 0 6px;
  }
  .mo-qty-inline {
    display: inline;
    font-size: 13px;
    font-weight: 600;
    color: var(--ink-mute);
    white-space: nowrap;
  }
  .mo-product { max-width: none; font-size: 16px; }
  .mo-no { font-size: 11px; white-space: normal; overflow-wrap: anywhere; }
  .mo-time { font-size: 13px; color: var(--ink-mute); }
  .mo-view { padding: 4px 0 4px 8px; }
}
</style>
