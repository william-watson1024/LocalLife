<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, afterSaleApi, reviewApi } from '../api'
import PageState from '../components/PageState.vue'
import VoucherCard from '../components/VoucherCard.vue'
import { usePagedList } from '../composables/usePagedList'

const router = useRouter()
const status = ref('')
const detail = ref(null)
const drawer = ref(false)
const voucher = ref(null)
const voucherLoading = ref(false)
const voucherFailed = ref(false)
const afterSale = ref(null)
const afterSaleLoading = ref(false)
const afterSaleFailed = ref(false)
// 售后工单：列表接口只有全局分页，打开详情时按 orderNo 在结果里取最近一条
const ticket = ref(null)
const ticketsLoading = ref(false)
const ticketsFailed = ref(false)
const ticketDialog = ref(false)
const ticketSubmitting = ref(false)
const ticketForm = ref({ type: 'REFUND', reason: '' })
const refundDialog = ref(false)
const refundTarget = ref(null)
const refundSubmitting = ref(false)
const refundForm = ref({ reasonCode: 'NOT_WANT', reasonText: '' })
const reviewDialog = ref(false)
const reviewTarget = ref(null)
// true = 查看已提交的评价，false = 填写评价
const reviewView = ref(false)
const reviewSubmitting = ref(false)
const reviewForm = ref({ rating: 5, content: '' })
// orderNo -> 评价行；null 表示「查过了，这单还没评价」。只有一个评价查询接口，
// 列表里已核销的订单在每页加载后并发查一次，不按行渲染时再逐个发请求。
const reviews = ref({})
let detailSeq = 0

// 每页 10 笔；切 tab 一律回到第一页，不能带着旧页码查
const { list, total, hasMore, loading, loadingMore, load } = usePagedList(
  async (page, size) => {
    const res = await api.myOrders({ status: status.value, page, size })
    // 评价状态只决定按钮文案，失败不能挡住订单列表（内部已吞掉错误）
    loadReviewStates(res.records)
    return res
  },
  10
)

const statusMap = {
  10: { text: '待支付', cls: 'status-10' },
  20: { text: '已支付', cls: 'status-20' },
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

const REFUND_REASONS = [
  { value: 'NOT_WANT', label: '不想要了' },
  { value: 'PLAN_CHANGED', label: '计划有变' },
  { value: 'WRONG_PURCHASE', label: '买错了' },
  { value: 'OTHER', label: '其他' }
]

const TICKET_TYPES = [
  { value: 'REFUND', label: '退款问题' },
  { value: 'OTHER', label: '其他' }
]

const TICKET_STATUS = {
  0: { text: '待处理', cls: 'ticket-status-0' },
  1: { text: '处理中', cls: 'ticket-status-1' },
  2: { text: '已解决', cls: 'ticket-status-2' },
  3: { text: '已关闭', cls: 'ticket-status-3' }
}

const TABS = [
  { value: '', label: '全部' },
  { value: '10', label: '待支付' },
  { value: '20', label: '已支付' },
  { value: '60', label: '已核销' },
  { value: '70', label: '退款中' },
  { value: '80', label: '已退款' },
  { value: '30', label: '已取消' },
  { value: '40', label: '已超时' }
]

function reasonLabel(code) {
  return REFUND_REASONS.find((r) => r.value === code)?.label || code || '未填写'
}

function pick(value) {
  status.value = value
  load(true)
}

// 售后进度独立加载：它失败只影响抽屉里的「售后进度」区，不挡住订单详情和券码
async function loadAfterSale(orderNo, seq) {
  afterSaleLoading.value = true
  afterSaleFailed.value = false
  try {
    const res = await api.afterSale(orderNo)
    if (seq !== detailSeq) return
    afterSale.value = res
  } catch {
    if (seq === detailSeq) afterSaleFailed.value = true
  } finally {
    if (seq === detailSeq) afterSaleLoading.value = false
  }
}

/**
 * 售后工单没有按订单查询的接口，拉一页自己的工单再按 orderNo 过滤，
 * 取创建时间最新的一条展示。工单加载失败只影响这一块，不挡住订单详情。
 */
async function loadTickets(orderNo, seq) {
  if (!orderNo) return
  ticketsLoading.value = true
  ticketsFailed.value = false
  try {
    const res = await afterSaleApi.myTickets({ page: 1, size: 100 })
    if (seq !== detailSeq) return
    const rows = Array.isArray(res?.records) ? res.records : []
    const mine = rows
      .filter((t) => t?.orderNo === orderNo)
      .sort((a, b) => {
        const byTime = String(b?.createdAt || '').localeCompare(String(a?.createdAt || ''))
        return byTime || String(b?.ticketNo || '').localeCompare(String(a?.ticketNo || ''))
      })
    ticket.value = mine[0] || null
  } catch {
    if (seq === detailSeq) ticketsFailed.value = true
  } finally {
    if (seq === detailSeq) ticketsLoading.value = false
  }
}

function ticketStatusText(value) {
  return TICKET_STATUS[value]?.text || (value == null ? '—' : value)
}

function ticketStatusCls(value) {
  return TICKET_STATUS[value]?.cls || ''
}

function ticketTypeText(value) {
  return TICKET_TYPES.find((t) => t.value === value)?.label || value || '—'
}

async function openDetail(o) {
  // 快速连点不同订单时，请求回来的顺序不一定是点击顺序。
  // 用序号 + orderNo 双重校验，只让最后一次点击的响应落地。
  const seq = ++detailSeq
  voucher.value = null
  voucherLoading.value = false
  voucherFailed.value = false
  afterSale.value = null
  afterSaleLoading.value = false
  afterSaleFailed.value = false
  ticket.value = null
  ticketsLoading.value = false
  ticketsFailed.value = false

  let d
  try {
    d = await api.order(o.orderNo)
  } catch {
    return
  }
  if (seq !== detailSeq || d.orderNo !== o.orderNo) return

  detail.value = d
  drawer.value = true
  loadAfterSale(d.orderNo, seq)
  loadTickets(d.orderNo, seq)
  // 抽屉底部的「评价 / 查看我的评价」要读这条状态；没有缓存的单调一次
  if (d.status === 60) loadReviewStates([d])

  // 已支付看待用券，已核销看用过的券（核销时间由后端带回来）
  if (d.status !== 20 && d.status !== 60) return

  voucherLoading.value = true
  try {
    const v = await api.voucher(d.orderNo)
    if (seq !== detailSeq) return
    if (!v || v.orderNo !== d.orderNo) {
      voucherFailed.value = true
      return
    }
    voucher.value = v
  } catch {
    if (seq === detailSeq) voucherFailed.value = true
  } finally {
    if (seq === detailSeq) voucherLoading.value = false
  }
}

async function goPay(o) {
  try {
    const res = await api.prepay(o.orderNo)
    router.push(res.payUrl)
  } catch { /* 已提示：状态不允许或已超时 */ }
}

async function cancel(o) {
  try {
    await ElMessageBox.confirm('取消后库存与优惠券会立即释放，确定吗？', '取消订单', {
      confirmButtonText: '确定取消',
      cancelButtonText: '再想想',
      type: 'warning'
    })
  } catch { return }

  const seq = ++detailSeq
  voucher.value = null
  voucherLoading.value = false
  voucherFailed.value = false
  afterSale.value = null
  afterSaleLoading.value = false
  afterSaleFailed.value = false
  ticket.value = null
  ticketsLoading.value = false
  ticketsFailed.value = false
  try {
    await api.cancelOrder(o.orderNo)
    ElMessage.success('已取消')
    await load()
    if (!drawer.value || seq !== detailSeq) return
    let fresh
    try {
      fresh = await api.order(o.orderNo)
    } catch {
      return
    }
    if (drawer.value && seq === detailSeq && detail.value?.orderNo === o.orderNo) {
      detail.value = fresh
      loadTickets(o.orderNo, seq)
    }
  } catch { /* 已提示 */ }
}

/** 打开退款申请弹窗：原因是下拉，补充说明选填，提交时随退款接口一起带上 */
function applyRefund(o) {
  refundTarget.value = o
  refundForm.value = { reasonCode: 'NOT_WANT', reasonText: '' }
  refundDialog.value = true
}

/** 退款成功后刷新列表、订单详情和售后进度；期间切走订单就不碰当前抽屉 */
async function refreshAfterRefund(orderNo, startSeq) {
  // 请求期间已经切到别的订单：只刷新列表，不碰当前详情和券卡
  if (startSeq !== detailSeq) {
    await load()
    return
  }

  // 申请成功后立刻作废在途券码请求，再清掉券卡；迟到的响应不能把它重新显示出来
  const seq = ++detailSeq
  voucher.value = null
  voucherLoading.value = false
  voucherFailed.value = false
  afterSale.value = null
  afterSaleLoading.value = false
  afterSaleFailed.value = false
  ticket.value = null
  ticketsLoading.value = false
  ticketsFailed.value = false
  await load()
  if (!drawer.value || seq !== detailSeq) return

  let fresh
  try {
    fresh = await api.order(orderNo)
  } catch {
    return
  }
  // 响应回来后再检查：期间可能已经切到别的订单
  if (drawer.value && seq === detailSeq
      && detail.value?.orderNo === orderNo && fresh.orderNo === orderNo) {
    detail.value = fresh
    loadAfterSale(orderNo, seq)
    loadTickets(orderNo, seq)
  }
}

async function submitRefund() {
  if (!refundTarget.value || refundSubmitting.value) return
  const orderNo = refundTarget.value.orderNo
  const reasonText = (refundForm.value.reasonText || '').trim()
  const body = { reasonCode: refundForm.value.reasonCode || 'OTHER' }
  if (reasonText) body.reasonText = reasonText

  const startSeq = detailSeq
  refundSubmitting.value = true
  try {
    await api.applyRefund(orderNo, body)
  } catch {
    return // 业务错误已由 request 提示
  } finally {
    refundSubmitting.value = false
  }

  refundDialog.value = false
  ElMessage.success('退款申请已提交')
  await refreshAfterRefund(orderNo, startSeq)
}

/** 自定义事件交给全局 AgentLauncher；未登录时由它自己跳登录页 */
function contactSupport() {
  window.dispatchEvent(new CustomEvent('ll:open-agent'))
}

function retryTickets() {
  if (detail.value?.orderNo) loadTickets(detail.value.orderNo, detailSeq)
}

/** 打开售后工单弹窗：类型默认「退款问题」，原因每次重新填写 */
function openTicketDialog() {
  if (!detail.value?.orderNo) return
  ticketForm.value = { type: 'REFUND', reason: '' }
  ticketDialog.value = true
}

async function submitTicket() {
  if (!detail.value || ticketSubmitting.value) return
  const orderNo = detail.value.orderNo
  const reason = (ticketForm.value.reason || '').trim()
  if (!reason) {
    ElMessage.warning('请填写工单原因')
    return
  }
  if (reason.length > 500) {
    ElMessage.warning('工单原因不能超过 500 字')
    return
  }

  const seq = detailSeq
  ticketSubmitting.value = true
  try {
    await afterSaleApi.createTicket({
      orderNo,
      type: ticketForm.value.type || 'OTHER',
      reason
    })
  } catch {
    return // 业务错误已由 request 统一提示
  } finally {
    ticketSubmitting.value = false
  }

  ticketDialog.value = false
  ElMessage.success('售后工单已提交')
  // 成功提示后重拉工单区；期间切走订单就不碰当前抽屉
  if (detail.value?.orderNo === orderNo) loadTickets(orderNo, seq)
}

/**
 * 列表里的「已核销」订单要区分「评价 / 已评价」：只查还没有缓存的单。
 * 一页最多 10 笔，用 allSettled 并发查完；任何一单失败都不影响其它单和列表本身。
 */
async function loadReviewStates(records) {
  const targets = (records || [])
    .filter((o) => o?.orderNo && o.status === 60 && !(o.orderNo in reviews.value))
  if (!targets.length) return

  const results = await Promise.allSettled(targets.map((o) => reviewApi.order(o.orderNo)))
  const next = { ...reviews.value }
  results.forEach((r, i) => {
    if (r.status !== 'fulfilled') return
    next[targets[i].orderNo] = r.value || null
  })
  reviews.value = next
}

const reviewOf = (orderNo) => (orderNo ? reviews.value[orderNo] || null : null)

/** 打开评价弹窗：已评价的只读回显，未评价的进入填写 */
function openReview(o) {
  if (!o?.orderNo) return
  reviewTarget.value = o
  reviewView.value = !!reviewOf(o.orderNo)
  reviewForm.value = { rating: 5, content: '' }
  reviewDialog.value = true
}

async function submitReview() {
  if (!reviewTarget.value || reviewSubmitting.value) return
  const rating = Number(reviewForm.value.rating) || 0
  if (rating < 1 || rating > 5) {
    ElMessage.warning('请先选择 1-5 星')
    return
  }

  const orderNo = reviewTarget.value.orderNo
  const content = (reviewForm.value.content || '').trim()
  const body = { orderNo, rating }
  if (content) body.content = content

  reviewSubmitting.value = true
  try {
    const created = await reviewApi.create(body)
    reviews.value = { ...reviews.value, [orderNo]: created }
    reviewDialog.value = false
    ElMessage.success('评价已提交')
  } catch {
    // 失败原因（该订单已评价 / 核销后才能评价 / 参数错误）已由 request 统一提示；
    // 顺手回查一次，避免按钮停在错误的状态上
    loadReviewStates([{ orderNo, status: 60 }])
  } finally {
    reviewSubmitting.value = false
  }
}

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')
const fmtShort = (t) => (t ? String(t).replace('T', ' ').slice(5, 16) : '—')

/** 多菜品订单才有 items；旧单 items 为空，继续按 productTitle / quantity 展示 */
function orderItems(o) {
  return Array.isArray(o?.items) && o.items.length ? o.items : null
}

function orderSummary(o) {
  const items = orderItems(o)
  if (!items) return o?.productTitle || '套餐'
  const total = items.reduce((sum, i) => sum + (Number(i.quantity) || 0), 0)
  const first = items[0]?.productTitle || '菜品'
  return items.length === 1 ? first : first + ' 等 ' + total + ' 件'
}

function orderQuantity(o) {
  const items = orderItems(o)
  if (!items) return o?.quantity ?? '—'
  return items.reduce((sum, i) => sum + (Number(i.quantity) || 0), 0)
}

/** 抽屉里的菜品明细：旧单回退成一行「套餐 × 数量」 */
function detailItemRows(o) {
  const items = orderItems(o)
  if (items) return items
  if (!o) return []
  return [{ productTitle: o.productTitle, quantity: o.quantity, legacy: true }]
}

const money = (v) => (v == null ? '—' : Number(v).toFixed(2))

onMounted(() => load(true))
</script>

<template>
  <div class="page">
    <section style="padding:40px 0 26px">
      <p class="eyebrow">Orders</p>
      <h1 class="hero-title" style="font-size:clamp(30px,4vw,46px);margin-top:14px">
        我的<span class="gold-text">订单</span>
      </h1>
      <p class="hero-sub">每一笔都留痕，每一步都可查。</p>
    </section>

    <div style="display:flex;gap:10px;align-items:center;margin-bottom:22px;flex-wrap:wrap">
      <span v-for="t in TABS" :key="t.value" class="chip"
            :class="{ 'chip-plain': status !== t.value }"
            style="cursor:pointer" @click="pick(t.value)">{{ t.label }}</span>
      <button class="btn-ghost" style="margin-left:auto" @click="load(true)">刷新</button>
      <span class="dim">共 {{ loading ? '—' : total }} 笔</span>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="还没有订单">
      <div class="order-list">
        <article v-for="o in list" :key="o.orderNo" class="order-card"
                 :class="{ 'is-pending': o.status === 10 }">
          <div class="order-card-head">
            <div style="flex:1;min-width:0">
              <h3 class="order-card-title">{{ orderSummary(o) }}</h3>
              <p class="order-card-meta">
                {{ o.orderNo }} · 数量 {{ orderQuantity(o) }} · {{ fmtShort(o.createdAt) }}
                <template v-if="o.status === 10"> · 截止 {{ fmtShort(o.payDeadline) }}</template>
              </p>
            </div>
            <span class="status-pill" :class="statusMap[o.status]?.cls">
              {{ statusMap[o.status]?.text || o.status }}
            </span>
          </div>

          <div class="order-card-foot">
            <div class="order-card-amount"><small>¥</small>{{ o.payAmount }}</div>

            <div class="order-card-actions">
              <button class="btn-text" @click="openDetail(o)">详情</button>
              <template v-if="o.status === 60">
                <button v-if="reviewOf(o.orderNo)" class="btn-text" @click="openReview(o)">
                  已评价
                </button>
                <button v-else class="btn-gold btn-sm" @click="openReview(o)">评价</button>
              </template>
              <template v-if="o.status === 10">
                <button class="btn-text danger" @click="cancel(o)">取消</button>
                <button class="btn-gold btn-sm" @click="goPay(o)">去支付</button>
              </template>
            </div>
          </div>
        </article>
      </div>

      <div v-if="hasMore" style="text-align:center;margin-top:26px">
        <button class="btn-ghost" :disabled="loadingMore" @click="load(false)">
          {{ loadingMore ? '加载中…' : '加载更多' }}
        </button>
      </div>
    </PageState>

    <el-drawer v-model="drawer" title="订单详情" size="min(440px, 92vw)">
      <el-descriptions v-if="detail" :column="1" border>
        <el-descriptions-item label="订单号">{{ detail.orderNo }}</el-descriptions-item>
        <el-descriptions-item label="套餐">{{ orderSummary(detail) }}</el-descriptions-item>
        <el-descriptions-item label="数量">{{ orderQuantity(detail) }}</el-descriptions-item>
        <el-descriptions-item label="原价">¥{{ detail.originalAmount }}</el-descriptions-item>
        <el-descriptions-item label="优惠">−¥{{ detail.discountAmount }}</el-descriptions-item>
        <el-descriptions-item label="应付">
          <span style="font-family:var(--font-serif);color:var(--gold-4);font-size:18px">¥{{ detail.payAmount }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="状态">
          <span class="status-pill" :class="statusMap[detail.status]?.cls">{{ statusMap[detail.status]?.text }}</span>
        </el-descriptions-item>
        <el-descriptions-item v-if="detail.refundStatus != null" label="退款状态">
          <span class="status-pill" :class="'status-' + detail.status">
            {{ REFUND_STATUS[detail.refundStatus] || detail.refundStatus }}
          </span>
        </el-descriptions-item>
        <el-descriptions-item v-if="detail.refundStatus === 5" label="退款说明">
          已转人工处理，具体到账结果以平台线下核对为准
        </el-descriptions-item>
        <el-descriptions-item v-if="detail.refundReason" label="退款原因">
          {{ detail.refundReason === 'USER_CANCEL' ? '用户申请' : detail.refundReason }}
        </el-descriptions-item>
        <el-descriptions-item v-if="detail.refundedAt" label="退款时间">{{ fmt(detail.refundedAt) }}</el-descriptions-item>
        <el-descriptions-item v-if="detail.refundLastError" label="失败原因">
          <span style="color:var(--danger)">{{ detail.refundLastError }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="下单时间">{{ fmt(detail.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="支付截止">{{ fmt(detail.payDeadline) }}</el-descriptions-item>
      </el-descriptions>

      <section v-if="detail" class="order-items">
        <h3 class="order-items-title">菜品明细</h3>
        <ul class="order-items-list">
          <li v-for="(it, idx) in detailItemRows(detail)" :key="idx" class="order-item-row">
            <div class="order-item-main">
              <span class="order-item-name">{{ it.productTitle || '套餐' }}</span>
              <span v-if="it.legacy" class="order-item-note">旧订单按套餐显示</span>
            </div>
            <span class="order-item-qty">
              <template v-if="!it.legacy && it.price != null">¥{{ money(it.price) }} × </template>
              {{ it.quantity ?? '—' }}
            </span>
            <span v-if="!it.legacy && it.amount != null" class="order-item-amount">
              ¥{{ money(it.amount) }}
            </span>
          </li>
        </ul>
      </section>

      <VoucherCard v-if="voucher" :voucher="voucher" />
      <p v-else-if="voucherLoading" class="drawer-voucher-state">券码加载中…</p>
      <p v-else-if="voucherFailed" class="drawer-voucher-state is-error">券码加载失败，请关闭后重试</p>

      <section class="after-sale">
        <div class="after-sale-head">
          <h3>售后进度</h3>
          <button type="button" class="btn-text" @click="contactSupport">联系客服</button>
        </div>

        <p v-if="afterSaleLoading" class="after-sale-state">售后信息加载中…</p>
        <p v-else-if="afterSaleFailed" class="after-sale-state is-error">售后信息加载失败，请稍后重试</p>
        <template v-else-if="afterSale">
          <template v-if="afterSale.refund">
            <p class="after-sale-reason">
              <span class="after-sale-label">申请原因</span>
              {{ afterSale.userReason ? reasonLabel(afterSale.userReason.code) : '未填写' }}
              <span v-if="afterSale.userReason?.text" class="after-sale-note">
                · {{ afterSale.userReason.text }}
              </span>
            </p>
            <p class="after-sale-reason">
              <span class="after-sale-label">退款状态</span>
              {{ REFUND_STATUS[afterSale.refund.status] || afterSale.refund.status }}
            </p>
            <p v-if="afterSale.refund.status === 5" class="after-sale-note">
              已转人工处理，具体到账结果以平台线下核对为准
            </p>
            <ol class="after-sale-timeline">
              <li v-for="item in afterSale.timeline" :key="item.key">
                <span class="after-sale-dot" />
                <div class="after-sale-item">
                  <p>{{ item.text }}</p>
                  <small v-if="item.time">{{ fmt(item.time) }}</small>
                </div>
              </li>
            </ol>
          </template>
          <p v-else class="after-sale-state">未申请售后</p>
        </template>
        <p v-else class="after-sale-state">未申请售后</p>
      </section>

      <section class="ticket-block">
        <div class="ticket-block-head">
          <h3>售后工单</h3>
          <span class="ticket-block-hint">平台处理进度与回复</span>
        </div>

        <p v-if="ticketsLoading" class="ticket-state">工单加载中…</p>
        <p v-else-if="ticketsFailed" class="ticket-state is-error">
          工单加载失败
          <button type="button" class="btn-text" @click="retryTickets">重试</button>
        </p>
        <div v-else-if="ticket" class="ticket-card">
          <div class="ticket-card-head">
            <span class="ticket-no">{{ ticket.ticketNo }}</span>
            <span class="status-pill" :class="ticketStatusCls(ticket.status)">
              {{ ticketStatusText(ticket.status) }}
            </span>
            <span class="ticket-type">{{ ticketTypeText(ticket.type) }}</span>
          </div>
          <p class="ticket-line">
            <span class="ticket-label">原因</span>{{ ticket.reason || '—' }}
          </p>
          <div v-if="ticket.adminReply" class="ticket-reply">
            <span class="ticket-label">平台回复</span>
            <p>{{ ticket.adminReply }}</p>
          </div>
          <p class="ticket-time">
            提交于 {{ fmt(ticket.createdAt) }}
            <template v-if="ticket.updatedAt"> · 更新于 {{ fmt(ticket.updatedAt) }}</template>
          </p>
        </div>
        <div v-else class="ticket-empty">
          <p class="ticket-state">还没有提交过售后工单，有问题可以在这里反馈。</p>
          <button type="button" class="btn-ghost btn-sm" @click="openTicketDialog">
            提交售后工单
          </button>
        </div>
      </section>

      <div v-if="detail && detail.status === 20" class="refund-action">
        <button class="btn-text danger" @click="applyRefund(detail)">申请退款</button>
      </div>

      <div v-if="detail && detail.status === 60" class="review-action">
        <button class="btn-gold btn-sm" @click="openReview(detail)">
          {{ reviewOf(detail.orderNo) ? '查看我的评价' : '评价本单' }}
        </button>
      </div>

      <div v-if="detail && detail.status === 10" style="margin-top:22px;display:flex;gap:10px">
        <button class="btn-gold" style="flex:1" @click="goPay(detail)">去支付</button>
        <button class="btn-ghost" style="flex:1" @click="cancel(detail)">取消订单</button>
      </div>
    </el-drawer>

    <el-dialog v-model="refundDialog" title="申请退款" width="min(420px, 92vw)"
               :close-on-click-modal="false" append-to-body>
      <el-form label-position="top">
        <el-form-item label="退款原因">
          <el-select v-model="refundForm.reasonCode" style="width:100%">
            <el-option v-for="r in REFUND_REASONS" :key="r.value"
                       :label="r.label" :value="r.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="补充说明（选填）">
          <el-input v-model="refundForm.reasonText" type="textarea" :rows="3"
                    maxlength="200" show-word-limit
                    placeholder="可以补充说明退款原因，最多 200 字" />
        </el-form-item>
      </el-form>
      <p class="refund-hint">退款将自动处理，请稍后查看订单；退款成功后券码失效。</p>
      <template #footer>
        <el-button :disabled="refundSubmitting" @click="refundDialog = false">再想想</el-button>
        <el-button type="primary" :loading="refundSubmitting" @click="submitRefund">
          确认申请
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="ticketDialog" title="提交售后工单" width="min(420px, 92vw)"
               :close-on-click-modal="false" append-to-body>
      <el-form label-position="top">
        <el-form-item label="工单类型">
          <el-select v-model="ticketForm.type" style="width:100%">
            <el-option v-for="t in TICKET_TYPES" :key="t.value"
                       :label="t.label" :value="t.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="问题描述">
          <el-input v-model="ticketForm.reason" type="textarea" :rows="4"
                    maxlength="500" show-word-limit
                    placeholder="请描述遇到的问题，1-500 字" />
        </el-form-item>
      </el-form>
      <p class="ticket-hint">
        提交后平台会尽快处理，处理结果会展示在订单详情的「售后工单」区；工单不会改变退款申请状态。
      </p>
      <template #footer>
        <el-button :disabled="ticketSubmitting" @click="ticketDialog = false">取消</el-button>
        <el-button type="primary" :loading="ticketSubmitting" @click="submitTicket">
          提交
        </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="reviewDialog" :title="reviewView ? '我的评价' : '评价本单'"
               width="min(420px, 92vw)" :close-on-click-modal="false" append-to-body>
      <template v-if="reviewView">
        <div class="review-view">
          <el-rate :model-value="reviewOf(reviewTarget?.orderNo)?.rating || 0" disabled />
          <p v-if="reviewOf(reviewTarget?.orderNo)?.content" class="review-view-text">
            {{ reviewOf(reviewTarget?.orderNo)?.content }}
          </p>
          <p v-else class="review-view-text is-empty">只打了星，没有写文字</p>
          <p class="review-view-time">{{ fmt(reviewOf(reviewTarget?.orderNo)?.createdAt) }}</p>
        </div>
      </template>
      <template v-else>
        <el-form label-position="top">
          <el-form-item label="评分">
            <el-rate v-model="reviewForm.rating" />
          </el-form-item>
          <el-form-item label="评价内容（选填）">
            <el-input v-model="reviewForm.content" type="textarea" :rows="4"
                      maxlength="500" show-word-limit
                      placeholder="说说这次到店体验，最多 500 字" />
          </el-form-item>
        </el-form>
        <p class="review-hint">核销后才能评价，一单只能评价一次，提交后不可修改。</p>
      </template>
      <template #footer>
        <el-button v-if="reviewView" @click="reviewDialog = false">关闭</el-button>
        <template v-else>
          <el-button :disabled="reviewSubmitting" @click="reviewDialog = false">取消</el-button>
          <el-button type="primary" :loading="reviewSubmitting" @click="submitReview">
            提交评价
          </el-button>
        </template>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* 抽屉在手机上只有 ~360px 宽：标签列不折行，避免「订单号 / 下单时间 / 支付截止」被拆成两行 */
:deep(.el-descriptions__label) { white-space: nowrap; }

.drawer-voucher-state {
  margin: 22px 0 0;
  padding: 18px;
  border: 1px dashed var(--line-2);
  border-radius: var(--r-md);
  color: var(--text-3);
  font-size: 12.5px;
  letter-spacing: .06em;
  text-align: center;
}
.drawer-voucher-state.is-error {
  color: var(--danger);
  border-color: rgba(217, 83, 79, .3);
}
.after-sale {
  margin-top: 22px;
  padding: 18px;
  border: 1px solid var(--line-2);
  border-radius: var(--r-md);
}
.after-sale-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}
.after-sale-head h3 {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .12em;
  color: var(--text-2);
}
.after-sale-state {
  margin: 0;
  color: var(--text-3);
  font-size: 12.5px;
  letter-spacing: .04em;
}
.after-sale-state.is-error { color: var(--danger); }
.after-sale-reason {
  margin: 6px 0 0;
  color: var(--text-2);
  font-size: 13px;
  line-height: 1.7;
}
.after-sale-label {
  display: inline-block;
  min-width: 64px;
  color: var(--text-3);
  font-size: 12px;
  letter-spacing: .06em;
}
.after-sale-note {
  color: var(--text-3);
  font-size: 12px;
  line-height: 1.7;
}
.after-sale-timeline {
  margin: 14px 0 0;
  padding: 0;
  list-style: none;
}
.after-sale-timeline li {
  position: relative;
  display: flex;
  gap: 10px;
  padding-bottom: 14px;
}
.after-sale-timeline li:last-child { padding-bottom: 0; }
.after-sale-timeline li:not(:last-child)::after {
  content: "";
  position: absolute;
  left: 3px;
  top: 12px;
  bottom: 0;
  width: 1px;
  background: var(--line-2);
}
.after-sale-dot {
  flex: none;
  width: 7px;
  height: 7px;
  margin-top: 5px;
  border-radius: 50%;
  background: var(--gold-4);
}
.after-sale-item p {
  margin: 0;
  color: var(--text-2);
  font-size: 12.5px;
  line-height: 1.6;
}
.after-sale-item small {
  color: var(--text-3);
  font-size: 11px;
  letter-spacing: .04em;
}
/* ---------- 售后工单 ---------- */
.ticket-block {
  margin-top: 22px;
  padding: 18px;
  border: 1px solid var(--line-2);
  border-radius: var(--r-md);
}
.ticket-block-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.ticket-block-head h3 {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .12em;
  color: var(--text-2);
}
.ticket-block-hint {
  font-size: 11.5px;
  letter-spacing: .04em;
  color: var(--text-3);
}
.ticket-state {
  margin: 0;
  color: var(--text-3);
  font-size: 12.5px;
  line-height: 1.7;
}
.ticket-state.is-error { color: var(--danger); }
.ticket-state .btn-text { margin-left: 6px; }
.ticket-card {
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: var(--r-sm);
  background: rgba(255, 255, 255, .02);
}
.ticket-card-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}
.ticket-no {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--text-1);
  word-break: break-all;
}
.ticket-type {
  margin-left: auto;
  font-size: 11.5px;
  color: var(--text-3);
}
.ticket-line {
  margin: 6px 0 0;
  color: var(--text-2);
  font-size: 12.5px;
  line-height: 1.75;
  white-space: pre-wrap;
  word-break: break-word;
}
.ticket-label {
  display: inline-block;
  min-width: 56px;
  margin-right: 4px;
  color: var(--text-3);
  font-size: 11.5px;
  letter-spacing: .06em;
}
.ticket-reply {
  margin-top: 10px;
  padding: 10px 12px;
  border-left: 2px solid var(--line-2);
  border-radius: 0 var(--r-sm) var(--r-sm) 0;
  background: rgba(201, 162, 39, .05);
}
.ticket-reply .ticket-label { display: block; margin: 0 0 4px; }
.ticket-reply p {
  margin: 0;
  color: var(--text-1);
  font-size: 12.5px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
}
.ticket-time {
  margin: 10px 0 0;
  color: var(--text-3);
  font-size: 11.5px;
  letter-spacing: .04em;
}
.ticket-empty {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
}
.ticket-empty .ticket-state { flex: 1 1 200px; }
.status-pill.ticket-status-0 {
  color: var(--gold-4);
  background: rgba(217, 182, 78, .10);
}
.status-pill.ticket-status-1 {
  color: var(--gold-4);
  background: rgba(217, 182, 78, .05);
  border-color: rgba(217, 182, 78, .24);
}
.status-pill.ticket-status-2 {
  color: var(--ok);
  background: rgba(127, 174, 106, .10);
  border-color: rgba(127, 174, 106, .30);
}
.status-pill.ticket-status-3 {
  color: var(--text-3);
  background: rgba(255, 255, 255, .03);
  border-color: rgba(255, 255, 255, .08);
}
.ticket-hint {
  margin: 2px 0 0;
  color: var(--text-3);
  font-size: 12px;
  line-height: 1.7;
}
.refund-hint {
  margin: 2px 0 0;
  color: var(--text-3);
  font-size: 12px;
  line-height: 1.7;
}
.refund-action {
  margin-top: 18px;
  text-align: right;
}
.review-action {
  margin-top: 18px;
  text-align: right;
}
.review-view-text {
  margin: 12px 0 0;
  color: var(--text-2);
  font-size: 13px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
}
.review-view-text.is-empty {
  color: var(--text-3);
}
.review-view-time {
  margin: 14px 0 0;
  color: var(--text-3);
  font-size: 12px;
  letter-spacing: .04em;
}
.review-hint {
  margin: 2px 0 0;
  color: var(--text-3);
  font-size: 12px;
  line-height: 1.7;
}
.order-items {
  margin-top: 18px;
  padding: 16px 18px;
  border: 1px solid var(--line-2);
  border-radius: var(--r-md);
}
.order-items-title {
  margin: 0 0 10px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .12em;
  color: var(--text-2);
}
.order-items-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.order-item-row {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 8px 0;
  border-bottom: 1px solid rgba(255, 255, 255, .05);
  font-size: 12.5px;
}
.order-item-row:last-child { border-bottom: none; }
.order-item-main {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
  flex: 1;
}
.order-item-name {
  color: var(--text-1);
  line-height: 1.6;
  word-break: break-word;
}
.order-item-note { color: var(--text-3); font-size: 11px; }
.order-item-qty { color: var(--text-2); white-space: nowrap; }
.order-item-amount {
  min-width: 76px;
  text-align: right;
  color: var(--gold-4);
  font-family: var(--font-serif);
  font-size: 14px;
  white-space: nowrap;
}
</style>
