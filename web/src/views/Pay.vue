<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'
import VoucherCard from '../components/VoucherCard.vue'

const route = useRoute()
const router = useRouter()

const loading = ref(true)
const paying = ref(false)
const order = ref(null)
const voucher = ref(null)
const voucherLoading = ref(false)
const voucherFailed = ref(false)
const now = ref(Date.now())
let timer = null

const deadlineMs = computed(() =>
  order.value?.payDeadline ? new Date(String(order.value.payDeadline)).getTime() : 0
)

const totalMs = computed(() => {
  if (!order.value?.createdAt || !deadlineMs.value) return 0
  return Math.max(1, deadlineMs.value - new Date(String(order.value.createdAt)).getTime())
})

const remains = computed(() => Math.max(0, Math.floor((deadlineMs.value - now.value) / 1000)))

const percent = computed(() =>
  totalMs.value ? Math.max(0, Math.min(100, (remains.value * 1000 / totalMs.value) * 100)) : 0
)

const timeText = computed(() => {
  const m = String(Math.floor(remains.value / 60)).padStart(2, '0')
  const s = String(remains.value % 60).padStart(2, '0')
  return m + ':' + s
})

const pending = computed(() => order.value?.status === 10 && remains.value > 0)
const expired = computed(() => order.value?.status === 10 && remains.value <= 0)

const closedText = computed(() =>
  order.value?.status === 30 ? '已取消' : order.value?.status === 40 ? '已超时' : '订单异常'
)

// 收据上的时间只到分钟：和订单列表、订单抽屉保持一致
const fmtMin = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '')

// 付过的钱叫「实付」，没付的才叫「应付」
const amountLabel = computed(() => {
  const s = order.value?.status
  return s === 20 || s === 60 || s === 70 || s === 80 ? '实付金额' : '应付金额'
})

// 多菜品订单的 items 由订单详情带回；旧单没有 items 时继续显示 productTitle/quantity
const payItems = computed(() => (Array.isArray(order.value?.items) ? order.value.items : []))
const payQuantity = computed(() => {
  if (!payItems.value.length) return order.value?.quantity
  return payItems.value.reduce((sum, i) => sum + (Number(i.quantity) || 0), 0)
})
const payTitle = computed(() => {
  if (!payItems.value.length) return order.value?.productTitle || '订单'
  const first = payItems.value[0]?.productTitle || order.value?.productTitle || '菜品'
  if (payItems.value.length === 1) return first
  return first + ' 等 ' + payQuantity.value + ' 件'
})

async function loadVoucher() {
  const s = order.value?.status
  // 已核销也要展示券卡：VoucherCard 会按 verifiedAt 显示「已核销」
  if (s !== 20 && s !== 60) {
    voucher.value = null
    voucherLoading.value = false
    voucherFailed.value = false
    return
  }
  voucherLoading.value = true
  voucherFailed.value = false
  try {
    voucher.value = await api.voucher(order.value.orderNo)
  } catch {
    voucher.value = null
    voucherFailed.value = true
  } finally {
    voucherLoading.value = false
  }
}

async function load() {
  loading.value = true
  try {
    order.value = await api.order(route.params.orderNo)
    await loadVoucher()
  } catch (e) {
    order.value = null
    voucher.value = null
    voucherLoading.value = false
    voucherFailed.value = false
  } finally {
    loading.value = false
  }
}

async function refreshPaid() {
  try {
    order.value = await api.order(order.value.orderNo)
    await loadVoucher()
  } catch { /* 已提示 */ }
}

async function pay() {
  if (paying.value || !pending.value) return
  paying.value = true
  try {
    const res = await api.mockConfirm(order.value.orderNo)
    if (res && res.paid) {
      await refreshPaid()
      ElMessage.success('支付成功')
    } else {
      ElMessage.error('支付未完成，请重试')
    }
  } catch (e) {
    /* 已提示 */
  } finally {
    paying.value = false
  }
}

async function cancel() {
  try {
    await ElMessageBox.confirm('取消后库存与优惠券会立即释放，确定吗？', '取消订单', {
      confirmButtonText: '确定取消',
      cancelButtonText: '再想想',
      type: 'warning'
    })
  } catch { return }

  try {
    await api.cancelOrder(order.value.orderNo)
    ElMessage.success('已取消')
    router.replace('/orders')
  } catch { /* 已提示 */ }
}

onMounted(() => {
  load()
  timer = setInterval(() => { now.value = Date.now() }, 1000)
})

onBeforeUnmount(() => clearInterval(timer))
</script>

<template>
  <div class="page pay-page">
    <div class="pay-head">
      <button type="button" class="btn-text pay-back" @click="router.back()">← 返回</button>
    </div>

    <PageState :loading="loading" :empty="!order" empty-text="订单不存在">
      <section class="pay-receipt">
        <header class="pay-receipt-head">
          <p v-if="order.status === 10" class="eyebrow">{{ expired ? '已超时' : '待支付' }}</p>
          <h1 class="pay-title">{{ payTitle }}</h1>
          <p class="pay-sub">
            <span class="pay-no">{{ order.orderNo }}</span>
            <span v-if="payQuantity > 1">数量 {{ payQuantity }}</span>
          </p>
        </header>

        <div class="pay-amount-row">
          <span class="pay-amount-label">{{ amountLabel }}</span>
          <div class="pay-amount"><small>¥</small>{{ Number(order.payAmount).toFixed(2) }}</div>
        </div>

        <!-- 待支付 -->
        <template v-if="pending">
          <div class="pay-clock">
            <div class="pay-clock-row">
              <span>剩余支付时间</span>
              <b>{{ timeText }}</b>
            </div>
            <div class="pay-bar" :class="{ urgent: remains <= 60 }"><i :style="{ width: percent + '%' }"></i></div>
          </div>

          <button class="btn-primary pay-cta" data-testid="pay-confirm" :disabled="paying" @click="pay">
            {{ paying ? '处理中…' : '确认支付' }}
          </button>
          <div class="pay-cancel-row">
            <button type="button" class="btn-text" @click="cancel">取消订单</button>
          </div>
        </template>

        <!-- 已超时 -->
        <template v-else-if="expired">
          <div class="pay-badge is-muted">已超时</div>
          <p class="pay-note">库存与优惠券已退回，需要的话重新下单即可。</p>
          <button class="btn-ghost pay-orders" @click="router.replace('/orders')">返回订单</button>
        </template>

        <!-- 已支付 / 已核销 -->
        <template v-else-if="order.status === 20 || order.status === 60">
          <div class="pay-badge" :class="order.status === 60 ? 'is-used' : 'is-ok'">
            {{ order.status === 60 ? '已核销' : '支付成功' }}
          </div>
          <p class="pay-note">
            <template v-if="order.status === 60">
              {{ fmtMin(order.verifiedAt) }} 在门店完成核销
            </template>
            <template v-else>{{ fmtMin(order.paidAt) }} 完成支付</template>
          </p>

          <VoucherCard v-if="voucher" :voucher="voucher" />
          <p v-else-if="voucherFailed" class="pay-voucher-state is-error">券码加载失败，请刷新重试</p>
          <p v-else class="pay-voucher-state">券码加载中…</p>

          <button class="btn-ghost pay-orders" @click="router.replace('/orders')">查看订单</button>
        </template>

        <!-- 退款中 / 已退款 -->
        <template v-else-if="order.status === 70 || order.status === 80">
          <div class="pay-badge is-muted">{{ order.status === 70 ? '退款中' : '已退款' }}</div>
          <p class="pay-note">
            <template v-if="order.status === 80">
              {{ order.refundedAt ? fmtMin(order.refundedAt) + ' 退款完成' : '退款已完成' }}
            </template>
            <template v-else>退款将自动处理，请稍后查看订单。</template>
          </p>
          <button class="btn-ghost pay-orders" @click="router.replace('/orders')">查看订单</button>
        </template>

        <!-- 已取消 / 异常 -->
        <template v-else>
          <div class="pay-badge is-muted">{{ closedText }}</div>
          <button class="btn-ghost pay-orders" @click="router.replace('/orders')">返回订单</button>
        </template>
      </section>
    </PageState>
  </div>
</template>

<style scoped>
.pay-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  max-width: 480px;
  margin: 0 auto;
}
.pay-back { padding-left: 0; }

.pay-receipt {
  --pay-pad: 32px;
  position: relative;
  max-width: 480px;
  margin: 24px auto 0;
  padding: var(--pay-pad);
  background: var(--ink-1);
  border: 2px solid var(--ink);
  box-shadow: var(--sh-hard);
}
.pay-receipt-head { min-width: 0; }
.pay-title {
  margin: 0;
  font-size: 26px;
  line-height: 1.35;
  letter-spacing: .01em;
  word-break: break-word;
}
.pay-receipt-head .eyebrow + .pay-title { margin-top: 16px; }
.pay-sub {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px 12px;
  margin: 8px 0 0;
  color: var(--ink-mute);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.pay-no {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  word-break: break-all;
}

.pay-amount-row {
  margin: 24px calc(var(--pay-pad) * -1) 0;
  padding: 20px var(--pay-pad);
  background: var(--ink);
  color: #fff;
}
.pay-amount-label {
  display: block;
  font-size: 12px;
  letter-spacing: .16em;
  color: rgba(255, 255, 255, .62);
}
.pay-amount {
  margin-top: 4px;
  font-size: 56px;
  font-weight: 800;
  line-height: 1.02;
  letter-spacing: -.03em;
  color: var(--lime);
  font-variant-numeric: tabular-nums;
}
.pay-amount small {
  margin-right: 4px;
  font-size: 24px;
  font-weight: 700;
  opacity: .85;
}

.pay-clock { margin-top: 24px; }
.pay-clock-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  font-size: 13px;
  color: var(--ink-mute);
}
.pay-clock-row b {
  font-size: 22px;
  font-weight: 800;
  line-height: 1;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.pay-bar {
  margin-top: 12px;
  height: 10px;
  border: 2px solid var(--ink);
  background: var(--ink-1);
  overflow: hidden;
}
.pay-bar i {
  display: block;
  height: 100%;
  background: var(--lime);
  transition: width .9s linear;
}
.pay-bar.urgent i { background: var(--danger); }

.pay-cta {
  width: 100%;
  margin-top: 24px;
  padding: 13px 22px;
  font-size: 16px;
}
.pay-cancel-row {
  margin-top: 12px;
  text-align: center;
}
.pay-cancel-row .btn-text { color: var(--ink-mute); }
.pay-cancel-row .btn-text:hover { color: var(--danger); }

.pay-note {
  margin: 16px 0 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--ink-mute);
}

.pay-voucher-state {
  margin: 24px 0 0;
  padding: 16px;
  border: 2px dashed var(--line-2);
  color: var(--ink-mute);
  font-size: 13px;
  letter-spacing: .04em;
  text-align: center;
}
.pay-voucher-state.is-error {
  color: var(--danger);
  border-color: var(--danger);
}

.pay-orders {
  margin-top: 24px;
  width: 100%;
}

.pay-badge {
  display: inline-flex;
  align-items: center;
  margin-top: 24px;
  padding: 8px 16px;
  border: 2px solid var(--ink);
  font-size: 14px;
  font-weight: 700;
  letter-spacing: .08em;
}
.pay-badge.is-ok { background: var(--ink); color: #fff; }
.pay-badge.is-used { background: var(--lime); color: var(--ink); }
.pay-badge.is-muted { border-color: var(--line-2); color: var(--ink-mute); }

@media (max-width: 520px) {
  .pay-receipt { --pay-pad: 24px; margin-top: 16px; }
  .pay-title { font-size: 22px; }
  .pay-amount { font-size: 44px; }
  .pay-amount small { font-size: 20px; }
  .pay-cta { font-size: 15px; }
}
</style>
