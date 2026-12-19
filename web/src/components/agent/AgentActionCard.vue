<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../../api'
import { formatTime, money, refundReasonText, refundStatusText } from './agentFormat'

const props = defineProps({
  action: { type: Object, required: true }
})
const emit = defineEmits(['update'])

const router = useRouter()
const submitting = ref(false)
const error = ref('')
const unavailable = ref(false)
const now = ref(Date.now())
let timer = null

const ORDER_STATUS_TEXT = {
  PENDING: '待确认',
  CONFIRMING: '处理中',
  EXECUTED: '已创建',
  CANCELLED: '已取消',
  EXPIRED: '已过期',
  FAILED: '确认失败'
}
const REFUND_ACTION_STATUS_TEXT = {
  PENDING: '待确认',
  CONFIRMING: '处理中',
  EXECUTED: '已提交',
  CANCELLED: '已取消',
  EXPIRED: '已过期',
  FAILED: '确认失败'
}

const summary = computed(() => props.action.summary || {})
const status = computed(() => props.action.status || 'PENDING')
const isRefund = computed(() => props.action.type === 'APPLY_REFUND')
const merchantName = computed(() => summary.value.merchantName || '商家')
const productTitle = computed(() => summary.value.productTitle || '下单确认')
const quantity = computed(() => summary.value.quantity ?? 1)
const refundOrderNo = computed(() => props.action.orderNo || summary.value.orderNo || '')
const refundAmount = computed(() => props.action.amount ?? summary.value.amount)
const refundReason = computed(() => refundReasonText(summary.value.reasonCode))
const refundProgress = computed(() => {
  const value = props.action.refundStatus
  if (value === null || value === undefined || value === '') return '未知状态'
  return refundStatusText(Number(value))
})

const expiresMs = computed(() => {
  const raw = props.action.expiresAt || summary.value.expiresAt
  if (!raw) return 0
  const t = new Date(String(raw).replace(' ', 'T')).getTime()
  return Number.isFinite(t) ? t : 0
})

const expiredLocal = computed(() =>
  status.value === 'EXPIRED' || (!!expiresMs.value && expiresMs.value <= now.value)
)
const executed = computed(() => status.value === 'EXECUTED')
const cancelled = computed(() => status.value === 'CANCELLED')
const confirming = computed(() => status.value === 'CONFIRMING')
const canConfirm = computed(() =>
  !submitting.value && !unavailable.value && !expiredLocal.value
  && (status.value === 'PENDING' || (status.value === 'FAILED' && !isRefund.value))
)
const canCancel = computed(() =>
  !submitting.value && !unavailable.value && !expiredLocal.value
  && (status.value === 'PENDING' || (status.value === 'FAILED' && !isRefund.value))
)

function isLegalRefundStatus(value) {
  return Number.isInteger(value) && value >= 0 && value <= 5
}

function isValidExecutedRefund(data) {
  if (!data || typeof data !== 'object' || data.status !== 'EXECUTED') return false
  const expectedOrderNo = props.action.orderNo || summary.value.orderNo || ''
  return !!expectedOrderNo
    && typeof data.orderNo === 'string'
    && data.orderNo === expectedOrderNo
    && isLegalRefundStatus(data.refundStatus)
}

const statusText = computed(() => {
  if (unavailable.value) return '不可用'
  if (expiredLocal.value && !executed.value && !cancelled.value) return '已过期'
  const labels = isRefund.value ? REFUND_ACTION_STATUS_TEXT : ORDER_STATUS_TEXT
  return labels[status.value] || status.value
})
const statusClass = computed(() => {
  if (unavailable.value) return 'is-muted'
  if (executed.value) return 'is-ok'
  if (cancelled.value || expiredLocal.value) return 'is-muted'
  if (status.value === 'FAILED') return 'is-danger'
  return 'is-pending'
})
// 待确认时左边的 kicker 已经说了状态，右上角只在状态真的变了之后才补一个 chip
const showStatusChip = computed(() =>
  status.value !== 'PENDING' || unavailable.value || expiredLocal.value
)

const confirmLabel = computed(() => {
  if (submitting.value) return '提交中…'
  if (isRefund.value) return status.value === 'FAILED' ? '重新确认退款' : '确认退款'
  if (status.value === 'FAILED') return '重新确认'
  return '确认下单'
})

const displayError = computed(() => error.value || (status.value === 'FAILED' ? props.action.errorMessage : ''))
const orderNo = computed(() => props.action.orderNo || '')
const payUrl = computed(() => (isRefund.value ? '' : props.action.payUrl || ''))

const expiryText = computed(() => {
  if (!props.action.expiresAt) return ''
  if (expiredLocal.value && !executed.value && !cancelled.value) return '已超过确认时间，请重新发起。'
  return `请在 ${formatTime(props.action.expiresAt)} 前确认`
})

function update(patch) {
  emit('update', patch)
}

function codeOf(e) {
  if (!e) return 0
  if (e.status && e.status !== 200) return e.status
  return e.code || 0
}

function goLogin() {
  const current = router.currentRoute.value
  if (current.path !== '/login') {
    router.push({ path: '/login', query: { redirect: current.fullPath } })
  }
}

async function refresh() {
  try {
    const data = await api.agentAction(props.action.actionId)
    if (!data) return ''
    if (isRefund.value) {
      if (data.status === 'EXECUTED' && !isValidExecutedRefund(data)) {
        return ''
      }
      update({
        status: data.status || status.value,
        orderNo: data.orderNo || props.action.orderNo || summary.value.orderNo || '',
        amount: data.amount ?? props.action.amount ?? summary.value.amount,
        refundStatus: data.refundStatus ?? props.action.refundStatus,
        expiresAt: data.expiresAt || props.action.expiresAt,
        errorMessage: data.errorMessage || ''
      })
    } else {
      update({
        status: data.status || status.value,
        orderNo: data.orderNo || '',
        payUrl: data.payUrl || '',
        expiresAt: data.expiresAt || props.action.expiresAt,
        errorMessage: data.errorMessage || ''
      })
    }
    return data.status || ''
  } catch (e) {
    const code = codeOf(e)
    if (code === 401) {
      goLogin()
      return ''
    }
    if (code === 410 || code === 404) {
      update({ status: 'EXPIRED' })
      return 'EXPIRED'
    }
    return ''
  }
}

async function confirm() {
  if (submitting.value || !canConfirm.value) return
  submitting.value = true
  error.value = ''
  try {
    const data = await api.confirmAgentAction(props.action.actionId)
    if (isRefund.value) {
      if (isValidExecutedRefund(data)) {
        update({
          status: 'EXECUTED',
          orderNo: data.orderNo,
          amount: data.amount ?? props.action.amount ?? summary.value.amount,
          refundStatus: data.refundStatus,
          payUrl: '',
          errorMessage: ''
        })
        ElMessage.success('退款申请已提交')
      } else if (data && data.status === 'FAILED') {
        update({
          status: 'FAILED',
          orderNo: data.orderNo || props.action.orderNo || summary.value.orderNo || '',
          amount: data.amount ?? props.action.amount ?? summary.value.amount,
          refundStatus: data.refundStatus ?? props.action.refundStatus,
          payUrl: '',
          errorMessage: data.errorMessage || ''
        })
      } else {
        error.value = '退款结果未知，请到订单页查看售后进度，请勿重复提交'
        unavailable.value = true
      }
    } else {
      if (data?.status === 'EXECUTED') {
        update({
          status: 'EXECUTED',
          orderNo: data.orderNo || '',
          payUrl: data.payUrl || '',
          errorMessage: ''
        })
        ElMessage.success('订单已创建')
      } else if (data && data.status === 'FAILED') {
        update({
          status: 'FAILED',
          orderNo: data.orderNo || '',
          payUrl: data.payUrl || '',
          errorMessage: data.errorMessage || ''
        })
      } else {
        error.value = '确认结果未知，请到订单页查看，请勿重复提交'
        unavailable.value = true
      }
    }
  } catch (e) {
    const code = codeOf(e)
    if (code === 401) {
      error.value = '登录已过期，请重新登录'
      goLogin()
    } else if (code === 404) {
      unavailable.value = true
      error.value = '动作不存在或已失效'
    } else if (code === 410) {
      error.value = '操作已过期，请重新发起'
      update({ status: 'EXPIRED' })
    } else if (code === 429) {
      error.value = '操作过于频繁，请稍后再试'
    } else if (code === 409) {
      error.value = e?.message || '状态已变化，请刷新后重试'
      const fresh = await refresh()
      if (fresh === 'EXECUTED') {
        error.value = ''
        if (isRefund.value) {
          ElMessage.success('退款申请已提交')
        } else {
          ElMessage.success('订单已创建')
        }
      }
    } else {
      error.value = e?.message || '确认失败，请稍后再试'
    }
  } finally {
    submitting.value = false
  }
}

async function cancel() {
  if (submitting.value || !canCancel.value) return
  submitting.value = true
  error.value = ''
  try {
    const data = await api.cancelAgentAction(props.action.actionId)
    update({ status: data?.status || 'CANCELLED', errorMessage: '' })
  } catch (e) {
    const code = codeOf(e)
    if (code === 401) {
      error.value = '登录已过期，请重新登录'
      goLogin()
    } else if (code === 404) {
      unavailable.value = true
      error.value = '动作不存在或已失效'
    } else if (code === 410) {
      error.value = '操作已过期，请重新发起'
      update({ status: 'EXPIRED' })
    } else if (code === 429) {
      error.value = '操作过于频繁，请稍后再试'
    } else if (code === 409) {
      error.value = e?.message || '状态已变化，请刷新后重试'
      await refresh()
    } else {
      error.value = e?.message || '取消失败，请稍后再试'
    }
  } finally {
    submitting.value = false
  }
}

function goPay() {
  const url = payUrl.value
  if (typeof url === 'string' && url.startsWith('/') && !url.startsWith('//')) {
    router.push(url)
    return
  }
  if (orderNo.value) {
    router.push('/pay/' + encodeURIComponent(orderNo.value))
    return
  }
  router.push('/orders')
}

onMounted(() => {
  timer = setInterval(() => { now.value = Date.now() }, 15000)
})
onBeforeUnmount(() => {
  if (timer) clearInterval(timer)
})
</script>

<template>
  <section class="agent-action" :class="'is-' + status.toLowerCase()">
    <header class="agent-action-head">
      <div class="agent-action-title">
        <p class="agent-action-kicker">{{ isRefund ? '待确认退款申请' : '待确认下单' }}</p>
        <h4>{{ isRefund ? '订单退款' : productTitle }}</h4>
      </div>
      <span v-if="showStatusChip" class="agent-action-status" :class="statusClass">{{ statusText }}</span>
    </header>

    <template v-if="isRefund">
      <p class="agent-action-meta">订单 {{ refundOrderNo || '—' }}</p>
      <div class="agent-action-lines">
        <div><span>订单号</span><span>{{ refundOrderNo || '—' }}</span></div>
        <div><span>退款原因</span><span>{{ refundReason }}</span></div>
        <div class="is-total"><span>退款金额</span><b>¥{{ money(refundAmount) }}</b></div>
      </div>
    </template>
    <template v-else>
      <p class="agent-action-meta">{{ merchantName }} · 数量 ×{{ quantity }}</p>
      <div class="agent-action-lines">
        <div><span>原价</span><span>¥{{ money(summary.originalAmount) }}</span></div>
        <div><span>优惠</span><span>−¥{{ money(summary.discountAmount) }}</span></div>
        <div class="is-total"><span>应付</span><b>¥{{ money(summary.payAmount) }}</b></div>
      </div>
    </template>

    <p v-if="expiryText && !executed && !cancelled" class="agent-action-expiry" :class="{ 'is-expired': expiredLocal }">
      {{ expiryText }}
    </p>

    <p v-if="displayError" class="agent-action-error" role="alert">{{ displayError }}</p>

    <div v-if="executed && !isRefund" class="agent-action-done">
      <p>订单已创建<template v-if="orderNo"> · <span class="agent-action-order">{{ orderNo }}</span></template></p>
      <button type="button" class="btn-primary btn-sm" @click="goPay">
        {{ payUrl ? '去支付' : '查看订单' }}
      </button>
    </div>

    <div v-else-if="executed && isRefund" class="agent-action-done">
      <p>退款申请已提交<template v-if="refundOrderNo"> · <span class="agent-action-order">{{ refundOrderNo }}</span></template></p>
      <p class="agent-action-refund-progress">
        退款进度：{{ refundProgress }}
        <template v-if="refundAmount !== null && refundAmount !== undefined"> · ¥{{ money(refundAmount) }}</template>
      </p>
    </div>

    <div v-else-if="cancelled" class="agent-action-done">
      <p>{{ isRefund ? '已取消，不会提交退款申请。' : '已取消，不会创建订单。' }}</p>
    </div>

    <div v-else-if="confirming" class="agent-action-done">
      <p>{{ isRefund ? '正在提交退款申请，请稍候…' : '正在处理，请稍候…' }}</p>
    </div>

    <div v-else class="agent-action-buttons">
      <button
        type="button"
        class="btn-primary btn-sm"
        :disabled="!canConfirm"
        @click="confirm"
      >{{ confirmLabel }}</button>
      <button
        type="button"
        class="btn-ghost btn-sm"
        :disabled="!canCancel"
        @click="cancel"
      >取消</button>
    </div>
  </section>
</template>

<style scoped>
.agent-action {
  width: 100%;
  padding: 16px;
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--ink-1);
}
.agent-action.is-executed,
.agent-action.is-cancelled,
.agent-action.is-expired { border-color: var(--line-2); }

.agent-action-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}
.agent-action-title { min-width: 0; }
.agent-action-kicker {
  display: inline-block;
  margin: 0;
  padding: 2px 8px;
  background: var(--lime);
  color: var(--ink);
  font-size: 11px;
  font-weight: 700;
  line-height: 1.6;
  letter-spacing: .06em;
}
.agent-action-title h4 {
  margin: 8px 0 0;
  color: var(--ink);
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 700;
  line-height: 1.4;
  letter-spacing: .01em;
}
.agent-action-status {
  flex: 0 0 auto;
  padding: 2px 8px;
  border: 1.5px solid var(--ink);
  border-radius: 0;
  font-size: 11px;
  font-weight: 700;
  line-height: 1.6;
  letter-spacing: .04em;
  white-space: nowrap;
}
.agent-action-status.is-pending { background: var(--lime); color: var(--ink); }
.agent-action-status.is-ok { background: var(--ink); color: var(--lime); }
.agent-action-status.is-muted { border-color: var(--line-2); color: var(--ink-mute); }
.agent-action-status.is-danger { border-color: var(--danger); color: var(--danger); }

.agent-action-meta {
  margin: 8px 0 0;
  color: var(--ink-mute);
  font-size: 13px;
  letter-spacing: .02em;
}

.agent-action-lines {
  margin-top: 12px;
  padding-top: 8px;
  border-top: 1px dashed var(--line-2);
}
.agent-action-lines > div {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding: 2px 0;
  color: var(--ink-soft);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.agent-action-lines > div > span:last-child { font-weight: 600; }
.agent-action-lines .is-total {
  margin-top: 4px;
  padding-top: 8px;
  border-top: 1px solid var(--line);
  color: var(--ink);
  font-size: 14px;
  font-weight: 700;
}
.agent-action-lines .is-total b {
  color: var(--ink);
  font-size: 22px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.02em;
}

.agent-action-expiry {
  margin: 4px 0 0;
  color: var(--ink-mute);
  font-size: 12px;
  line-height: 1.7;
  font-variant-numeric: tabular-nums;
}
.agent-action-expiry.is-expired { color: var(--danger); }

.agent-action-error {
  margin: 8px 0 0;
  padding: 8px 10px;
  border: 1.5px solid var(--danger);
  border-left-width: 6px;
  border-radius: 0;
  background: var(--ink-1);
  color: var(--danger);
  font-size: 12px;
  line-height: 1.7;
}

.agent-action-buttons,
.agent-action-done {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
}
.agent-action-buttons .btn-primary { flex: 1 1 auto; }
.agent-action-buttons .btn-ghost { flex: 0 0 auto; }

.agent-action-done { flex-wrap: wrap; justify-content: space-between; }
.agent-action-done p {
  margin: 0;
  color: var(--ink-soft);
  font-size: 13px;
  line-height: 1.6;
}
.agent-action-order {
  color: var(--ink-mute);
  font-size: 12px;
  letter-spacing: .02em;
  word-break: break-all;
}
</style>
