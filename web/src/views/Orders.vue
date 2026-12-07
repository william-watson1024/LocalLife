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
  <div class="page orders-page">
    <header class="page-head">
      <div class="page-title-row">
        <h1>我的<span class="accent-text">订单</span></h1>
        <span class="eyebrow">共 {{ loading ? '—' : total }} 笔</span>
      </div>
      <p class="page-sub">每一笔都留痕，每一步都可查。待支付订单请留意支付截止时间。</p>
    </header>

    <div class="order-filter">
      <div class="order-tabs" role="group" aria-label="按状态筛选订单">
        <button
          v-for="t in TABS"
          :key="t.value"
          type="button"
          class="order-tab"
          :class="{ on: status === t.value }"
          :aria-pressed="status === t.value"
          @click="pick(t.value)"
        >{{ t.label }}</button>
      </div>
      <button type="button" class="btn-ghost btn-sm" @click="load(true)">刷新</button>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="还没有订单">
      <div class="order-list">
        <article
          v-for="o in list"
          :key="o.orderNo"
          class="order-card"
          :class="{ 'is-pending': o.status === 10 }"
        >
          <div class="order-card-head">
            <div class="order-main">
              <h3 class="order-card-title">{{ orderSummary(o) }}</h3>
              <p class="order-card-meta">
                <span class="oc-no">{{ o.orderNo }}</span>
                <span>数量 ×{{ orderQuantity(o) }}</span>
                <span>{{ fmtShort(o.createdAt) }} 下单</span>
                <span v-if="o.status === 10" class="oc-deadline">截止 {{ fmtShort(o.payDeadline) }}</span>
              </p>
            </div>
            <span class="status-pill" :class="statusMap[o.status]?.cls">
              {{ statusMap[o.status]?.text || o.status }}
            </span>
          </div>

          <div class="order-card-foot">
            <p class="oc-price">
              <span class="oc-price-label">应付</span>
              <span class="order-card-amount"><small>¥</small>{{ money(o.payAmount) }}</span>
            </p>
            <div class="order-card-actions">
              <button type="button" class="btn-text" @click="openDetail(o)">查看详情</button>
              <template v-if="o.status === 60">
                <button v-if="reviewOf(o.orderNo)" type="button" class="btn-text" @click="openReview(o)">
                  查看评价
                </button>
                <button v-else type="button" class="btn-primary btn-sm" @click="openReview(o)">评价本单</button>
              </template>
              <template v-if="o.status === 10">
                <button type="button" class="btn-text danger" @click="cancel(o)">取消</button>
                <button type="button" class="btn-primary btn-sm" @click="goPay(o)">去支付</button>
              </template>
            </div>
          </div>
        </article>
      </div>

      <div v-if="hasMore" class="orders-more">
        <button class="btn-ghost" :disabled="loadingMore" @click="load(false)">
          {{ loadingMore ? '加载中…' : '加载更多' }}
        </button>
      </div>
    </PageState>

    <el-drawer v-model="drawer" title="订单详情" class="order-drawer" size="min(460px, 94vw)">
      <template v-if="detail">
        <section class="drawer-summary">
          <div class="ds-top">
            <span class="status-pill" :class="statusMap[detail.status]?.cls">
              {{ statusMap[detail.status]?.text || detail.status }}
            </span>
            <span v-if="detail.status === 10" class="ds-deadline">
              支付截止 {{ fmt(detail.payDeadline) }}
            </span>
          </div>
          <div class="ds-price">
            <span class="ds-label">应付</span>
            <span class="ds-amount"><small>¥</small>{{ money(detail.payAmount) }}</span>
          </div>
        </section>

        <dl class="detail-grid">
          <div class="dg-row">
            <dt>订单号</dt>
            <dd class="is-mono">{{ detail.orderNo }}</dd>
          </div>
          <div class="dg-row">
            <dt>套餐</dt>
            <dd>{{ orderSummary(detail) }}</dd>
          </div>
          <div class="dg-row">
            <dt>数量</dt>
            <dd class="is-num">{{ orderQuantity(detail) }}</dd>
          </div>
          <div class="dg-row">
            <dt>原价</dt>
            <dd class="is-num">¥{{ money(detail.originalAmount) }}</dd>
          </div>
          <div class="dg-row">
            <dt>优惠</dt>
            <dd class="is-num">−¥{{ money(detail.discountAmount) }}</dd>
          </div>
          <div class="dg-row is-strong">
            <dt>应付</dt>
            <dd class="is-num">¥{{ money(detail.payAmount) }}</dd>
          </div>
          <div v-if="detail.refundStatus != null" class="dg-row">
            <dt>退款状态</dt>
            <dd>{{ REFUND_STATUS[detail.refundStatus] || detail.refundStatus }}</dd>
          </div>
          <div v-if="detail.refundStatus === 5" class="dg-row">
            <dt>退款说明</dt>
            <dd>已转人工处理，具体到账结果以平台线下核对为准</dd>
          </div>
          <div v-if="detail.refundReason" class="dg-row">
            <dt>退款原因</dt>
            <dd>{{ detail.refundReason === 'USER_CANCEL' ? '用户申请' : detail.refundReason }}</dd>
          </div>
          <div v-if="detail.refundedAt" class="dg-row">
            <dt>退款时间</dt>
            <dd>{{ fmt(detail.refundedAt) }}</dd>
          </div>
          <div v-if="detail.refundLastError" class="dg-row">
            <dt>失败原因</dt>
            <dd class="is-danger">{{ detail.refundLastError }}</dd>
          </div>
          <div class="dg-row">
            <dt>下单时间</dt>
            <dd>{{ fmt(detail.createdAt) }}</dd>
          </div>
          <div class="dg-row">
            <dt>支付截止</dt>
            <dd>{{ fmt(detail.payDeadline) }}</dd>
          </div>
        </dl>

        <section class="drawer-block order-items">
          <div class="drawer-block-head">
            <h3>菜品明细</h3>
            <span class="dim">共 {{ orderQuantity(detail) }} 件</span>
          </div>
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

        <section class="drawer-block after-sale">
          <div class="drawer-block-head">
            <h3>售后进度</h3>
            <button type="button" class="btn-text" @click="contactSupport">联系客服</button>
          </div>

          <p v-if="afterSaleLoading" class="block-state">售后信息加载中…</p>
          <p v-else-if="afterSaleFailed" class="block-state is-error">售后信息加载失败，请稍后重试</p>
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
            <p v-else class="block-state">未申请售后</p>
          </template>
          <p v-else class="block-state">未申请售后</p>
        </section>

        <section class="drawer-block ticket-block">
          <div class="drawer-block-head">
            <h3>售后工单</h3>
            <span class="block-hint">平台处理进度与回复</span>
          </div>

          <p v-if="ticketsLoading" class="block-state">工单加载中…</p>
          <p v-else-if="ticketsFailed" class="block-state is-error">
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
            <p class="block-state">还没有提交过售后工单，有问题可以在这里反馈。</p>
            <button type="button" class="btn-ghost btn-sm" @click="openTicketDialog">
              提交售后工单
            </button>
          </div>
        </section>

        <div v-if="detail.status === 10 || detail.status === 20 || detail.status === 60" class="drawer-actions">
          <template v-if="detail.status === 10">
            <button type="button" class="btn-primary" @click="goPay(detail)">去支付</button>
            <button type="button" class="btn-ghost" @click="cancel(detail)">取消订单</button>
          </template>
          <template v-else-if="detail.status === 20">
            <button type="button" class="btn-ghost" @click="applyRefund(detail)">申请退款</button>
          </template>
          <template v-else>
            <button type="button" class="btn-primary" @click="openReview(detail)">
              {{ reviewOf(detail.orderNo) ? '查看我的评价' : '评价本单' }}
            </button>
          </template>
        </div>
      </template>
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
      <p class="dialog-hint">退款将自动处理，请稍后查看订单；退款成功后券码失效。</p>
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
      <p class="dialog-hint">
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
        <p class="dialog-hint">核销后才能评价，一单只能评价一次，提交后不可修改。</p>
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
/* ---------- 页头 ---------- */
.page-head {
  padding: 0 0 24px;
  border-bottom: 2px solid var(--ink);
  margin-bottom: 24px;
}
.page-title-row {
  display: flex;
  align-items: flex-end;
  gap: 16px;
  flex-wrap: wrap;
}
.page-head h1 {
  margin: 0;
  font-size: clamp(32px, 4vw, 46px);
  line-height: 1.12;
  letter-spacing: -.01em;
}
.page-sub {
  margin: 12px 0 0;
  max-width: 640px;
  color: var(--ink-mute);
  font-size: 15px;
  line-height: 1.8;
}

/* ---------- 状态筛选 ---------- */
.order-filter {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-bottom: 20px;
  flex-wrap: wrap;
}
.order-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  flex: 1 1 auto;
  min-width: 0;
}
.order-tab {
  padding: 8px 16px;
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--ink-1);
  color: var(--ink);
  font-family: var(--font-sans);
  font-size: 14px;
  font-weight: 700;
  line-height: 1.4;
  letter-spacing: .02em;
  cursor: pointer;
  transition: background .16s ease, color .16s ease;
}
.order-tab:hover { background: var(--lime); }
.order-tab.on { background: var(--ink); color: #fff; }

/* ---------- 订单卡 ---------- */
.order-card { padding: 24px; }
.order-main { flex: 1 1 auto; min-width: 0; }
.order-card-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  align-items: baseline;
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.oc-no {
  flex: 0 0 auto;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--ink-soft);
  word-break: break-all;
}
.oc-deadline {
  color: var(--ink);
  font-weight: 700;
  box-shadow: inset 0 -7px 0 var(--lime);
}
.oc-price {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 0;
}
.oc-price-label {
  font-size: 13px;
  color: var(--ink-mute);
}
.orders-more {
  margin-top: 24px;
  text-align: center;
}

/* ---------- 详情抽屉 ---------- */
:deep(.el-drawer__header) {
  margin: 0;
  padding: 16px 24px;
  border-bottom: 2px solid var(--ink);
  color: var(--ink);
}
:deep(.el-drawer__title) {
  font-family: var(--font-display);
  font-size: 22px;
  font-weight: 700;
}
:deep(.el-drawer__body) { padding: 24px; }

.drawer-summary {
  padding-bottom: 20px;
  border-bottom: 2px solid var(--ink);
}
.ds-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.ds-deadline {
  font-size: 13px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.ds-price {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  margin-top: 16px;
}
.ds-label {
  font-size: 14px;
  font-weight: 600;
  color: var(--ink-soft);
  letter-spacing: .08em;
}
.ds-amount {
  font-size: 40px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
}
.ds-amount small {
  margin-right: 4px;
  font-size: 20px;
  font-weight: 700;
}

.detail-grid { margin: 8px 0 0; }
.dg-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 0;
  border-bottom: 1px solid var(--line);
}
.dg-row:last-child { border-bottom: 0; }
.dg-row dt {
  flex: 0 0 auto;
  font-size: 14px;
  color: var(--ink-mute);
}
.dg-row dd {
  margin: 0;
  min-width: 0;
  text-align: right;
  font-size: 14px;
  color: var(--ink);
  line-height: 1.7;
  word-break: break-word;
}
.dg-row .is-mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  word-break: break-all;
}
.dg-row .is-num {
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.dg-row.is-strong dd { font-size: 16px; font-weight: 800; }
.dg-row .is-danger { color: var(--danger); }

.drawer-block {
  margin-top: 24px;
  padding-top: 20px;
  border-top: 2px solid var(--ink);
}
.drawer-block-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.drawer-block-head h3 {
  margin: 0;
  font-size: 18px;
  letter-spacing: .02em;
}
.block-hint,
.block-state {
  margin: 0;
  color: var(--ink-mute);
  font-size: 13px;
  line-height: 1.7;
}
.block-state.is-error { color: var(--danger); }
.block-state .btn-text { margin-left: 4px; }

.order-items-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.order-item-row {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 12px 0;
  border-bottom: 1px solid var(--line);
  font-size: 14px;
}
.order-item-row:last-child { border-bottom: 0; padding-bottom: 0; }
.order-item-main {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
  flex: 1 1 auto;
}
.order-item-name {
  color: var(--ink);
  line-height: 1.6;
  word-break: break-word;
}
.order-item-note { color: var(--ink-mute); font-size: 12px; }
.order-item-qty {
  color: var(--ink-soft);
  font-size: 13px;
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
.order-item-amount {
  min-width: 88px;
  text-align: right;
  color: var(--ink);
  font-weight: 800;
  font-size: 15px;
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}

.drawer-voucher-state {
  margin: 24px 0 0;
  padding: 16px;
  border: 2px dashed var(--line-2);
  color: var(--ink-mute);
  font-size: 13px;
  letter-spacing: .04em;
  text-align: center;
}
.drawer-voucher-state.is-error {
  color: var(--danger);
  border-color: var(--danger);
}

/* ---------- 售后进度 ---------- */
.after-sale-reason {
  margin: 8px 0 0;
  color: var(--ink-soft);
  font-size: 14px;
  line-height: 1.7;
}
.after-sale-label {
  display: inline-block;
  min-width: 64px;
  color: var(--ink-mute);
  font-size: 13px;
}
.after-sale-note {
  color: var(--ink-mute);
  font-size: 13px;
  line-height: 1.7;
}
.after-sale-timeline {
  margin: 16px 0 0;
  padding: 0;
  list-style: none;
}
.after-sale-timeline li {
  position: relative;
  display: flex;
  gap: 12px;
  padding-bottom: 16px;
}
.after-sale-timeline li:last-child { padding-bottom: 0; }
.after-sale-timeline li:not(:last-child)::after {
  content: "";
  position: absolute;
  left: 4px;
  top: 12px;
  bottom: 0;
  width: 1px;
  background: var(--line-2);
}
.after-sale-dot {
  flex: none;
  width: 9px;
  height: 9px;
  margin-top: 5px;
  background: var(--ink);
}
.after-sale-timeline li:first-child .after-sale-dot { background: var(--lime); border: 1px solid var(--ink); }
.after-sale-item p {
  margin: 0;
  color: var(--ink-soft);
  font-size: 14px;
  line-height: 1.65;
}
.after-sale-item small {
  color: var(--ink-mute);
  font-size: 12px;
  letter-spacing: .02em;
}

/* ---------- 售后工单 ---------- */
.ticket-card {
  padding: 16px;
  border: 1px solid var(--line-2);
  background: var(--ink-3);
}
.ticket-card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.ticket-no {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--ink);
  word-break: break-all;
}
.ticket-type {
  margin-left: auto;
  font-size: 12px;
  color: var(--ink-mute);
}
.ticket-line {
  margin: 4px 0 0;
  color: var(--ink-soft);
  font-size: 13px;
  line-height: 1.75;
  white-space: pre-wrap;
  word-break: break-word;
}
.ticket-label {
  display: inline-block;
  min-width: 56px;
  margin-right: 4px;
  color: var(--ink-mute);
  font-size: 12px;
}
.ticket-reply {
  margin-top: 12px;
  padding: 12px;
  border-left: 4px solid var(--lime);
  background: var(--ink-1);
}
.ticket-reply .ticket-label { display: block; margin: 0 0 4px; }
.ticket-reply p {
  margin: 0;
  color: var(--ink);
  font-size: 13px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
}
.ticket-time {
  margin: 12px 0 0;
  color: var(--ink-mute);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}
.ticket-empty {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.ticket-empty .block-state { flex: 1 1 200px; }

.status-pill.ticket-status-0 { background: var(--lime); }
.status-pill.ticket-status-1 { background: var(--ink); color: var(--lime); }
.status-pill.ticket-status-2 { color: var(--ok); border-color: var(--ok); }
.status-pill.ticket-status-3 { color: var(--ink-mute); border-color: var(--line-2); }

.dialog-hint {
  margin: 4px 0 0;
  color: var(--ink-mute);
  font-size: 13px;
  line-height: 1.7;
}

.drawer-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 24px;
}
.drawer-actions > .btn-primary,
.drawer-actions > .btn-ghost { flex: 1 1 140px; }

/* ---------- 评价弹窗 ---------- */
.review-view-text {
  margin: 12px 0 0;
  color: var(--ink-soft);
  font-size: 14px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
}
.review-view-text.is-empty { color: var(--ink-mute); }
.review-view-time {
  margin: 16px 0 0;
  color: var(--ink-mute);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

/* 评价星星跟黑白体系：不用 Element Plus 默认金色 */
:deep(.el-rate) {
  --el-rate-fill-color: var(--ink);
  --el-rate-void-color: var(--ink-4);
  --el-rate-disabled-void-color: var(--ink-4);
}

@media (max-width: 640px) {
  .order-filter {
    gap: 12px;
    justify-content: space-between;
  }
  .order-tabs { flex-basis: 100%; }
  .order-filter > .btn-ghost { margin-left: auto; }
  .order-tab { padding: 6px 12px; font-size: 13px; }
  .order-card { padding: 16px; }
  .order-card-actions { width: 100%; justify-content: flex-end; }
  .oc-price { width: 100%; }
  :deep(.el-drawer__body) { padding: 16px; }
  .ds-amount { font-size: 34px; }
  .dg-row { gap: 12px; }
  .dg-row dd { max-width: 68%; }
}
</style>
