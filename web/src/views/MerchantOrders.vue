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

function fmt(t) {
  return t ? String(t).replace('T', ' ').slice(0, 19) : '—'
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
      <section class="mo-head">
        <p class="eyebrow">Orders</p>
        <h1 class="mo-title">店铺订单</h1>
        <p class="mo-sub">
          按支付时间倒序查看本店订单与售后状态；数据来自商家读模型，刚发生的操作可能有短暂延迟。
        </p>

        <div class="mo-actions">
          <div class="mo-tabs">
            <span v-for="t in TABS" :key="t.key" class="chip"
                  :class="{ 'chip-plain': tab !== t.key }"
                  @click="pickTab(t.key)">{{ t.label }}</span>
          </div>
          <div class="mo-search">
            <el-input v-model="keywordInput" placeholder="订单号 / 套餐名" clearable
                      @keyup.enter="search" @clear="clearKeyword" />
            <button class="btn-ghost" @click="search">搜索</button>
            <button class="btn-ghost" @click="load(true)">刷新</button>
          </div>
        </div>
      </section>

      <PageState :loading="loading" :empty="!list.length" :empty-text="emptyText">
        <div class="mo-table-wrap">
          <table class="mo-table">
            <thead>
              <tr>
                <th>订单号</th>
                <th>套餐</th>
                <th>数量</th>
                <th>实付</th>
                <th>订单状态</th>
                <th>支付时间</th>
                <th>退款状态</th>
                <th style="text-align:right">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in list" :key="row.orderNo">
                <td><span class="mo-no">{{ row.orderNo }}</span></td>
                <td><div class="mo-product">{{ row.productTitle }}</div></td>
                <td class="mo-num">× {{ row.quantity }}</td>
                <td><span class="mo-amount">{{ amountText(row.payAmount) }}</span></td>
                <td>
                  <span class="status-pill" :class="orderStatusCls(row)">
                    {{ orderStatusText(row) }}
                  </span>
                </td>
                <td class="mo-time">{{ fmt(row.paidAt) }}</td>
                <td>
                  <span v-if="row.refundStatus != null" class="status-pill" :class="refundStatusCls(row)">
                    {{ refundStatusText(row) }}
                  </span>
                  <span v-else class="mo-dim">—</span>
                </td>
                <td style="text-align:right">
                  <button class="btn-text" @click="openDetail(row)">查看</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="hasMore" class="mo-more">
          <button class="btn-ghost" :disabled="loadingMore" @click="load(false)">
            {{ loadingMore ? '加载中…' : `加载更多（共 ${total} 笔）` }}
          </button>
        </div>
      </PageState>

      <el-drawer v-model="drawer" title="订单详情" size="min(460px, 92vw)">
        <div v-loading="detailLoading" style="min-height:120px">
          <el-descriptions v-if="detail" :column="1" border label-width="88px">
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
.mo-head { padding: 10px 0 24px; }
.mo-title {
  margin: 14px 0 0;
  font-size: clamp(27px, 4vw, 38px);
  line-height: 1.2;
  letter-spacing: .04em;
}
.mo-sub { margin: 12px 0 0; max-width: 680px; font-size: 13px; line-height: 1.9; color: var(--text-2); }
.mo-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  margin-top: 26px;
  flex-wrap: wrap;
}
.mo-tabs { display: flex; gap: 10px; flex-wrap: wrap; }
.mo-tabs .chip { cursor: pointer; }
.mo-search { display: flex; align-items: center; gap: 8px; }
.mo-search .el-input { width: 220px; }

.mo-table-wrap {
  overflow-x: auto;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: linear-gradient(180deg, var(--ink-3), var(--ink-2));
}
.mo-table { width: 100%; min-width: 980px; border-collapse: collapse; }
.mo-table th {
  padding: 13px 14px;
  text-align: left;
  font-size: 10.5px;
  font-weight: 500;
  letter-spacing: .16em;
  color: var(--text-3);
  border-bottom: 1px solid var(--line);
  white-space: nowrap;
}
.mo-table td {
  padding: 15px 14px;
  vertical-align: middle;
  border-bottom: 1px solid rgba(255, 255, 255, .05);
  font-size: 13px;
}
.mo-table td:last-child,
.mo-table th:last-child,
.mo-table .status-pill { white-space: nowrap; }
.mo-table tr:last-child td { border-bottom: none; }
.mo-table tbody tr:hover { background: rgba(255, 255, 255, .018); }

.mo-no {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--text-2);
  white-space: nowrap;
}
.mo-product { max-width: 220px; line-height: 1.5; }
.mo-num { color: var(--text-2); white-space: nowrap; }
.mo-amount {
  font-family: var(--font-serif);
  font-size: 17px;
  color: var(--gold-4);
  white-space: nowrap;
}
.mo-time { font-size: 12px; line-height: 1.6; color: var(--text-2); white-space: nowrap; }
.mo-dim { color: var(--text-3); }
.mo-more { text-align: center; margin-top: 24px; }
.mo-detail-amount { font-family: var(--font-serif); font-size: 21px; color: var(--gold-4); }
/* 抽屉很窄时描述表的标签列会被压成两行（「下单/时间」），锁成单行让值列让位 */
:deep(.el-descriptions__label) { white-space: nowrap; }
:deep(.el-descriptions__content) { overflow-wrap: anywhere; }

.mo-items {
  margin-top: 18px;
  padding: 16px 18px;
  border: 1px solid var(--line-2);
  border-radius: var(--r-md);
}
.mo-items h3 {
  margin: 0 0 10px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .12em;
  color: var(--text-2);
}
.mo-items ul {
  list-style: none;
  margin: 0;
  padding: 0;
}
.mo-items li {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 8px 0;
  border-bottom: 1px solid rgba(255, 255, 255, .05);
  font-size: 12.5px;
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
.mo-item-name { color: var(--text-1); line-height: 1.6; word-break: break-word; }
.mo-item-note { color: var(--text-3); font-size: 11px; }
.mo-item-qty { color: var(--text-2); white-space: nowrap; }
.mo-item-amount {
  min-width: 76px;
  text-align: right;
  color: var(--gold-4);
  font-family: var(--font-serif);
  font-size: 14px;
  white-space: nowrap;
}

@media (max-width: 720px) {
  .mo-actions { align-items: stretch; }
  .mo-search { width: 100%; flex-wrap: wrap; }
  .mo-search .el-input { flex: 1 1 160px; width: auto; }
  .mo-search .btn-ghost { flex: 0 0 auto; }
}
</style>
