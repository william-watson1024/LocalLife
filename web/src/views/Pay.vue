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
  <div class="page">
    <div class="pay-head">
      <button class="btn-text" @click="router.back()">← 返回</button>
      <span class="dim">支付</span>
    </div>

    <PageState :loading="loading" :empty="!order" empty-text="订单不存在">
      <section class="pay-receipt panel">
        <p class="eyebrow">Payment</p>
        <h1 class="pay-title">{{ payTitle }}</h1>
        <p class="pay-sub">{{ order.orderNo }} · 数量 {{ payQuantity }}</p>

        <div class="pay-amount"><small>¥</small>{{ Number(order.payAmount).toFixed(2) }}</div>

        <!-- 待支付 -->
        <template v-if="pending">
          <div class="pay-clock">
            <div class="pay-clock-row">
              <span>剩余支付时间</span>
              <b>{{ timeText }}</b>
            </div>
            <div class="pay-bar" :class="{ urgent: remains <= 60 }"><i :style="{ width: percent + '%' }"></i></div>
          </div>

          <button class="btn-gold pay-cta" :disabled="paying" @click="pay">
            {{ paying ? '处理中…' : '确认支付' }}
          </button>
          <button class="pay-link" @click="cancel">取消订单</button>

          <p class="pay-note">mock 渠道：后端会签一条回调报文，走的是真实的回调处理链路。</p>
        </template>

        <!-- 已超时 -->
        <template v-else-if="expired">
          <div class="pay-badge muted-badge">已超时</div>
          <p class="pay-note">库存与优惠券已退回，需要的话重新下单即可。</p>
          <button class="btn-ghost" style="margin-top:18px" @click="router.replace('/orders')">返回订单</button>
        </template>

        <!-- 已支付 / 已核销 -->
        <template v-else-if="order.status === 20 || order.status === 60">
          <div class="pay-badge" :class="order.status === 60 ? 'used-badge' : 'ok-badge'">
            {{ order.status === 60 ? '✓ 已核销' : '✓ 支付成功' }}
          </div>
          <p class="pay-note">
            <template v-if="order.status === 60">
              {{ String(order.verifiedAt).replace('T', ' ').slice(0, 19) }} 在门店完成核销
            </template>
            <template v-else>{{ String(order.paidAt).replace('T', ' ').slice(0, 19) }} 完成支付</template>
          </p>

          <VoucherCard v-if="voucher" :voucher="voucher" />
          <p v-else-if="voucherFailed" class="pay-voucher-pending is-error">券码加载失败，请刷新重试</p>
          <p v-else class="pay-voucher-pending">券码加载中…</p>

          <button class="btn-ghost pay-orders" @click="router.replace('/orders')">查看订单</button>
        </template>

        <!-- 退款中 / 已退款 -->
        <template v-else-if="order.status === 70 || order.status === 80">
          <div class="pay-badge muted-badge">{{ order.status === 70 ? '退款中' : '已退款' }}</div>
          <p class="pay-note">
            <template v-if="order.status === 80">
              {{ order.refundedAt ? String(order.refundedAt).replace('T', ' ').slice(0, 19) + ' 退款完成' : '退款已完成' }}
            </template>
            <template v-else>退款将自动处理，请稍后查看订单。</template>
          </p>
          <button class="btn-ghost" style="margin-top:18px" @click="router.replace('/orders')">查看订单</button>
        </template>

        <!-- 已取消 / 异常 -->
        <template v-else>
          <div class="pay-badge muted-badge">{{ closedText }}</div>
          <button class="btn-ghost" style="margin-top:18px" @click="router.replace('/orders')">返回订单</button>
        </template>
      </section>
    </PageState>
  </div>
</template>

<style scoped>
.pay-head {
  display: flex;
  align-items: center;
  gap: 12px;
  max-width: 460px;
  margin: 26px auto 0;
}
.pay-head .btn-text { padding-left: 0; }

.pay-receipt {
  position: relative;
  max-width: 460px;
  margin: 26px auto 0;
  padding: 40px 36px 32px;
  text-align: center;
  overflow: hidden;
}
/* 顶部一道细金线，像小票的压边 */
.pay-receipt::before {
  content: "";
  position: absolute;
  left: 50%; top: 0;
  width: 120px; height: 1px;
  transform: translateX(-50%);
  background: linear-gradient(90deg, transparent, var(--gold-3), transparent);
}

.pay-title {
  font-size: 19px;
  margin: 14px 0 0;
  letter-spacing: .03em;
  line-height: 1.5;
}
.pay-sub { margin: 8px 0 0; font-size: 12px; color: var(--text-3); letter-spacing: .06em; }

.pay-amount {
  margin-top: 26px;
  font-family: var(--font-serif);
  font-size: 56px;
  line-height: 1;
  color: var(--gold-4);
  letter-spacing: .01em;
}
.pay-amount small { font-size: 24px; margin-right: 3px; opacity: .8; }

.pay-clock { margin-top: 30px; text-align: left; }
.pay-clock-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  font-size: 12px;
  letter-spacing: .08em;
  color: var(--text-3);
}
.pay-clock-row b {
  font-family: var(--font-serif);
  font-size: 20px;
  letter-spacing: .04em;
  color: var(--gold-4);
}
.pay-bar {
  margin-top: 12px;
  height: 3px;
  border-radius: 3px;
  background: rgba(255, 255, 255, .10);
  overflow: hidden;
}
.pay-bar i {
  display: block;
  height: 100%;
  border-radius: 3px;
  background: linear-gradient(90deg, var(--gold-2), var(--gold-4));
  box-shadow: 0 0 8px rgba(217, 182, 78, .35);
  transition: width .9s linear;
}
.pay-bar.urgent i {
  background: linear-gradient(90deg, #9e3a35, var(--danger));
  box-shadow: 0 0 8px rgba(217, 83, 79, .3);
}

.pay-cta { width: 100%; margin-top: 28px; padding: 13px 22px; }

.pay-link {
  margin-top: 14px;
  border: none;
  background: none;
  color: var(--text-3);
  font-size: 12.5px;
  letter-spacing: .08em;
  cursor: pointer;
  transition: color .2s ease;
}
.pay-link:hover { color: var(--danger); }

.pay-note {
  margin: 18px 0 0;
  font-size: 11.5px;
  line-height: 1.9;
  color: var(--text-3);
}

.pay-voucher-pending {
  margin: 22px 0 0;
  padding: 18px;
  border: 1px dashed var(--line-2);
  border-radius: var(--r-md);
  color: var(--text-3);
  font-size: 12.5px;
  letter-spacing: .06em;
}
.pay-voucher-pending.is-error {
  color: var(--danger);
  border-color: rgba(217, 83, 79, .3);
}

.pay-orders { margin-top: 24px; }

.pay-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-top: 26px;
  padding: 7px 18px;
  border-radius: 999px;
  font-size: 13px;
  letter-spacing: .1em;
  border: 1px solid var(--line-2);
}
.ok-badge { color: var(--ok); border-color: rgba(127, 174, 106, .35); background: rgba(127, 174, 106, .08); }
.used-badge { color: var(--gold-4); border-color: rgba(217, 182, 78, .35); background: rgba(217, 182, 78, .08); }
.muted-badge { color: var(--text-3); border-color: rgba(255, 255, 255, .1); background: rgba(255, 255, 255, .03); }

@media (max-width: 520px) {
  .pay-receipt { margin-top: 12px; padding: 32px 22px 26px; }
  .pay-amount { font-size: 46px; }
}
</style>
