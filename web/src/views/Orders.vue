<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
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
let detailSeq = 0

// 每页 10 笔；切 tab 一律回到第一页，不能带着旧页码查
const { list, total, hasMore, loading, loadingMore, load } = usePagedList(
  (page, size) => api.myOrders({ status: status.value, page, size }),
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

function pick(value) {
  status.value = value
  load(true)
}

async function openDetail(o) {
  // 快速连点不同订单时，请求回来的顺序不一定是点击顺序。
  // 用序号 + orderNo 双重校验，只让最后一次点击的响应落地。
  const seq = ++detailSeq
  voucher.value = null
  voucherLoading.value = false
  voucherFailed.value = false

  let d
  try {
    d = await api.order(o.orderNo)
  } catch {
    return
  }
  if (seq !== detailSeq || d.orderNo !== o.orderNo) return

  detail.value = d
  drawer.value = true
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
    }
  } catch { /* 已提示 */ }
}

async function applyRefund(o) {
  try {
    await ElMessageBox.confirm(
      '退款将自动处理，请稍后查看订单；退款成功后券码失效。',
      '申请退款',
      { confirmButtonText: '确认申请', cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  const startSeq = detailSeq
  try {
    await api.applyRefund(o.orderNo)
  } catch {
    return // 业务错误已由 request 提示
  }

  ElMessage.success('退款申请已提交')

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
  await load()
  if (!drawer.value || seq !== detailSeq) return

  let fresh
  try {
    fresh = await api.order(o.orderNo)
  } catch {
    return
  }
  // 响应回来后再检查：期间可能已经切到别的订单
  if (drawer.value && seq === detailSeq
      && detail.value?.orderNo === o.orderNo && fresh.orderNo === o.orderNo) {
    detail.value = fresh
  }
}

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')
const fmtShort = (t) => (t ? String(t).replace('T', ' ').slice(5, 16) : '—')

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
      <span class="dim">共 {{ total }} 笔</span>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="还没有订单">
      <div class="order-list">
        <article v-for="o in list" :key="o.orderNo" class="order-card"
                 :class="{ 'is-pending': o.status === 10 }">
          <div class="order-card-head">
            <div style="flex:1;min-width:0">
              <h3 class="order-card-title">{{ o.productTitle }}</h3>
              <p class="order-card-meta">
                {{ o.orderNo }} · 数量 {{ o.quantity }} · {{ fmtShort(o.createdAt) }}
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
        <el-descriptions-item label="套餐">{{ detail.productTitle }}</el-descriptions-item>
        <el-descriptions-item label="数量">{{ detail.quantity }}</el-descriptions-item>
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

      <VoucherCard v-if="voucher" :voucher="voucher" />
      <p v-else-if="voucherLoading" class="drawer-voucher-state">券码加载中…</p>
      <p v-else-if="voucherFailed" class="drawer-voucher-state is-error">券码加载失败，请关闭后重试</p>

      <div v-if="detail && detail.status === 20" class="refund-action">
        <button class="btn-text danger" @click="applyRefund(detail)">申请退款</button>
      </div>

      <div v-if="detail && detail.status === 10" style="margin-top:22px;display:flex;gap:10px">
        <button class="btn-gold" style="flex:1" @click="goPay(detail)">去支付</button>
        <button class="btn-ghost" style="flex:1" @click="cancel(detail)">取消订单</button>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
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
.refund-action {
  margin-top: 18px;
  text-align: right;
}
</style>
