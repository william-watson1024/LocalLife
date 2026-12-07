<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../../api'
import { formatTime, money } from './agentFormat'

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

const STATUS_TEXT = {
  PENDING: '待确认',
  CONFIRMING: '处理中',
  EXECUTED: '已创建',
  CANCELLED: '已取消',
  EXPIRED: '已过期',
  FAILED: '确认失败'
}

const summary = computed(() => props.action.summary || {})
const status = computed(() => props.action.status || 'PENDING')
const merchantName = computed(() => summary.value.merchantName || '商家')
const productTitle = computed(() => summary.value.productTitle || '下单确认')
const quantity = computed(() => summary.value.quantity ?? 1)

const expiresMs = computed(() => {
  const raw = props.action.expiresAt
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
  && (status.value === 'PENDING' || status.value === 'FAILED')
)
const canCancel = computed(() =>
  !submitting.value && !unavailable.value && !expiredLocal.value
  && (status.value === 'PENDING' || status.value === 'FAILED')
)

const statusText = computed(() => {
  if (unavailable.value) return '不可用'
  if (expiredLocal.value && !executed.value && !cancelled.value) return '已过期'
  return STATUS_TEXT[status.value] || status.value
})
const statusClass = computed(() => {
  if (unavailable.value) return 'is-muted'
  if (executed.value) return 'is-ok'
  if (cancelled.value || expiredLocal.value) return 'is-muted'
  if (status.value === 'FAILED') return 'is-danger'
  return 'is-pending'
})

const confirmLabel = computed(() => {
  if (submitting.value) return '提交中…'
  if (status.value === 'FAILED') return '重新确认'
  return '确认下单'
})

const displayError = computed(() => error.value || (status.value === 'FAILED' ? props.action.errorMessage : ''))
const orderNo = computed(() => props.action.orderNo || '')
const payUrl = computed(() => props.action.payUrl || '')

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
    update({
      status: data.status || status.value,
      orderNo: data.orderNo || '',
      payUrl: data.payUrl || '',
      expiresAt: data.expiresAt || props.action.expiresAt,
      errorMessage: data.errorMessage || ''
    })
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
    update({
      status: data?.status || 'EXECUTED',
      orderNo: data?.orderNo || '',
      payUrl: data?.payUrl || '',
      errorMessage: ''
    })
    ElMessage.success('订单已创建')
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
        ElMessage.success('订单已创建')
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
        <p class="agent-action-kicker">待确认下单</p>
        <h4>{{ productTitle }}</h4>
      </div>
      <span class="agent-action-status" :class="statusClass">{{ statusText }}</span>
    </header>

    <p class="agent-action-meta">{{ merchantName }} · 数量 ×{{ quantity }}</p>

    <div class="agent-action-lines">
      <div><span>原价</span><span>¥{{ money(summary.originalAmount) }}</span></div>
      <div><span>优惠</span><span>−¥{{ money(summary.discountAmount) }}</span></div>
      <div class="is-total"><span>应付</span><b>¥{{ money(summary.payAmount) }}</b></div>
    </div>

    <p v-if="!executed && !cancelled" class="agent-action-note">订单尚未创建，确认后才会下单。</p>
    <p v-if="expiryText && !executed && !cancelled" class="agent-action-expiry" :class="{ 'is-expired': expiredLocal }">
      {{ expiryText }}
    </p>

    <p v-if="displayError" class="agent-action-error" role="alert">{{ displayError }}</p>

    <div v-if="executed" class="agent-action-done">
      <p>订单已创建<template v-if="orderNo"> · <span class="agent-action-order">{{ orderNo }}</span></template></p>
      <button type="button" class="btn-primary btn-sm" @click="goPay">
        {{ payUrl ? '去支付' : '查看订单' }}
      </button>
    </div>

    <div v-else-if="cancelled" class="agent-action-done">
      <p>已取消，不会创建订单。</p>
    </div>

    <div v-else-if="confirming" class="agent-action-done">
      <p>正在处理，请稍候…</p>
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

.agent-action-note {
  margin: 8px 0 0;
  color: var(--ink-soft);
  font-size: 12px;
  line-height: 1.7;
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
