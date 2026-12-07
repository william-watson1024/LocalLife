<script setup>
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { couponStatusText, formatTime, money, orderStatusText } from './agentFormat'
import AgentVoucherCard from './AgentVoucherCard.vue'

const props = defineProps({
  card: { type: Object, required: true }
})

const router = useRouter()
const type = computed(() => props.card.type)
const payload = computed(() => props.card.data || {})
const items = computed(() => {
  const d = payload.value
  if (Array.isArray(d.items)) return d.items
  if (d.item) return [d.item]
  return []
})
const solo = computed(() => items.value[0] || null)

const title = computed(() => {
  switch (type.value) {
    case 'merchants':
    case 'merchant': return '商家'
    case 'products':
    case 'product': return '套餐'
    case 'coupons': return '我的优惠券'
    case 'quote': return '价格估算'
    case 'orders':
    case 'order': return '订单'
    case 'voucherStatus': return '到店券状态'
    case 'voucher': return '到店券'
    default: return '结果'
  }
})

const countText = computed(() => {
  const n = items.value.length
  if (type.value === 'merchants') return `${n} 家`
  if (type.value === 'products') return `${n} 个`
  if (type.value === 'coupons') return `${n} 张`
  if (type.value === 'orders') return `${n} 笔`
  return ''
})

const quote = computed(() => (type.value === 'quote' ? solo.value : null))
const voucher = computed(() => (type.value === 'voucherStatus' ? solo.value : null))

const quoteCouponLine = computed(() => {
  const q = quote.value
  if (!q) return ''
  if (!q.userCouponId) return '未使用优惠券'
  if (q.couponApplied) return '优惠券已抵扣'
  return q.couponReason ? `优惠券不可用：${q.couponReason}` : '优惠券不可用'
})

const voucherLabel = computed(() => {
  const v = voucher.value
  if (!v) return ''
  if (v.orderStatus === '已核销') return '券已核销'
  return v.hasVoucher ? '有可用到店券' : '暂无可用到店券'
})

function goMerchant(m) {
  if (m?.id != null) router.push('/merchants/' + m.id)
}

function goProduct(p) {
  if (p?.merchantId != null) router.push('/merchants/' + p.merchantId)
  else router.push('/merchants')
}

function goOrder(o) {
  if (o?.orderNo) router.push('/orders?orderNo=' + encodeURIComponent(o.orderNo))
}

function goOrderPage() {
  const url = voucher.value?.orderUrl
  if (typeof url === 'string' && url.startsWith('/orders')) {
    router.push(url)
    return
  }
  if (solo.value?.orderNo) router.push('/orders?orderNo=' + encodeURIComponent(solo.value.orderNo))
}
</script>

<template>
  <section class="agent-card" :class="'is-' + type">
    <header class="agent-card-head">
      <span>{{ title }}</span>
      <span v-if="countText">{{ countText }}</span>
    </header>

    <template v-if="type === 'merchants' || type === 'merchant'">
      <button
        v-for="m in items"
        :key="'m' + m.id"
        type="button"
        class="agent-item"
        @click="goMerchant(m)"
      >
        <span class="agent-item-row">
          <span class="agent-item-title">{{ m.name }}</span>
          <span class="agent-item-side">★ {{ m.rating ?? '—' }}</span>
        </span>
        <span class="agent-item-meta">{{ m.category || '商家' }} · 人均 ¥{{ money(m.avgPrice) }}</span>
        <span v-if="m.address" class="agent-item-sub">{{ m.address }}</span>
        <span class="agent-item-tags">
          <span v-if="m.hasPrivateRoom" class="agent-mini-chip">包间</span>
          <span v-if="m.metroDistanceM" class="agent-mini-chip is-plain">地铁 {{ m.metroDistanceM }}m</span>
          <span v-if="m.spicyLevel" class="agent-mini-chip is-plain">辣度 {{ m.spicyLevel }}/3</span>
        </span>
      </button>
    </template>

    <template v-else-if="type === 'products' || type === 'product'">
      <button
        v-for="p in items"
        :key="'p' + p.id"
        type="button"
        class="agent-item"
        @click="goProduct(p)"
      >
        <span class="agent-item-row">
          <span class="agent-item-title">{{ p.title }}</span>
          <span class="agent-item-side" :class="{ 'is-muted': Number(p.stock) <= 0 }">
            {{ Number(p.stock) > 0 ? '余 ' + p.stock : '售罄' }}
          </span>
        </span>
        <span class="agent-item-meta">
          <b class="agent-price">¥{{ money(p.salePrice) }}</b>
          <s v-if="p.originalPrice != null">¥{{ money(p.originalPrice) }}</s>
          <span v-if="p.soldCount != null" class="agent-item-dim">已售 {{ p.soldCount }}</span>
        </span>
        <span v-if="p.description" class="agent-item-sub is-clamp">{{ p.description }}</span>
        <span class="agent-item-link">查看商家套餐 →</span>
      </button>
    </template>

    <template v-else-if="type === 'coupons'">
      <div v-for="c in items" :key="'c' + c.userCouponId" class="agent-coupon">
        <span class="agent-coupon-amount"><small>¥</small>{{ money(c.discountAmount, 0) }}</span>
        <span class="agent-coupon-main">
          <span class="agent-coupon-threshold">满 ¥{{ money(c.thresholdAmount, 0) }} 可用</span>
          <span class="agent-item-dim">有效期至 {{ formatTime(c.expireAt) }}</span>
        </span>
        <span class="agent-mini-chip" :class="{ 'is-plain': c.status !== 0 }">{{ couponStatusText(c.status) }}</span>
      </div>
    </template>

    <div v-else-if="type === 'quote' && quote" class="agent-quote">
      <div class="agent-quote-title">{{ quote.productTitle }}</div>
      <div class="agent-quote-meta">
        {{ quote.merchantName || '商家' }} · 数量 {{ quote.quantity }}
      </div>

      <div class="agent-quote-lines">
        <div><span>原价</span><span>¥{{ money(quote.originalAmount) }}</span></div>
        <div><span>优惠</span><span>−¥{{ money(quote.discountAmount) }}</span></div>
        <div class="is-total"><span>应付</span><b>¥{{ money(quote.payAmount) }}</b></div>
      </div>

      <div class="agent-quote-badges">
        <span class="agent-mini-chip is-lime">估算，未下单</span>
        <span v-if="quote.inStock === false" class="agent-mini-chip is-danger">库存不足</span>
        <span v-else class="agent-mini-chip is-plain">库存 {{ quote.availableStock ?? '—' }}</span>
      </div>

      <p class="agent-card-note">{{ quoteCouponLine }}</p>
    </div>

    <template v-else-if="type === 'orders' || type === 'order'">
      <button
        v-for="(o, index) in items"
        :key="'o' + o.orderNo"
        type="button"
        class="agent-item"
        @click="goOrder(o)"
      >
        <span class="agent-item-row">
          <span class="agent-item-title">{{ type === 'orders' ? `${index + 1}. ` : '' }}{{ o.productTitle }}</span>
          <span class="status-pill" :class="'status-' + o.status">{{ orderStatusText(o.status) }}</span>
        </span>
        <span class="agent-item-meta">
          {{ o.merchantName || o.orderNo }} · 数量 {{ o.quantity }}
        </span>
        <span class="agent-item-row is-foot">
          <span class="agent-item-dim">{{ o.paidAt ? '购买' : '创建' }} {{ formatTime(o.paidAt || o.createdAt) }}</span>
          <b class="agent-price">¥{{ money(o.payAmount) }}</b>
        </span>
      </button>
      <p v-if="payload.hasMore" class="agent-card-note">还有更多匹配订单，可以让助手继续查下一页。</p>
    </template>

    <AgentVoucherCard v-else-if="type === 'voucher' && solo?.orderNo" :order-no="solo.orderNo" />

    <div v-else-if="type === 'voucherStatus' && voucher" class="agent-voucher">
      <div class="agent-item-row">
        <span class="agent-voucher-label">{{ voucherLabel }}</span>
        <span class="agent-mini-chip is-plain">{{ voucher.orderStatus || '—' }}</span>
      </div>
      <p v-if="voucher.verifiedAt" class="agent-card-note">核销时间：{{ formatTime(voucher.verifiedAt) }}</p>
      <button type="button" class="agent-link-btn" @click="goOrderPage">去订单页查看 →</button>
      <p class="agent-card-note is-dim">可以告诉助手「出示这张券」，直接在对话中查看券码。</p>
    </div>
  </section>
</template>

<style scoped>
.agent-card {
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--ink-1);
  overflow: hidden;
}
.agent-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  border-bottom: 2px solid var(--ink);
  background: var(--ink-3);
  color: var(--ink);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .06em;
}
.agent-card-head > span:last-child:not(:first-child) {
  font-size: 12px;
  font-weight: 600;
  letter-spacing: .02em;
  color: var(--ink-mute);
}

.agent-item {
  display: block;
  width: 100%;
  padding: 12px;
  border: none;
  background: transparent;
  color: inherit;
  font-family: var(--font-sans);
  text-align: left;
  cursor: pointer;
  transition: background .16s ease;
}
.agent-item + .agent-item { border-top: 1px solid var(--line); }
.agent-item:hover { background: rgba(217, 255, 74, .22); }

.agent-item-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  min-width: 0;
}
.agent-item-row.is-foot { margin-top: 4px; align-items: center; }
.agent-item-title {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--ink);
  font-size: 14px;
  font-weight: 600;
  letter-spacing: .01em;
}
.agent-item-side {
  flex: 0 0 auto;
  color: var(--ink-soft);
  font-size: 12px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.agent-item-side.is-muted { color: var(--ink-mute); }
.agent-item-meta {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 4px;
  color: var(--ink-soft);
  font-size: 13px;
  line-height: 1.5;
}
.agent-item-meta s { color: var(--ink-mute); font-size: 12px; }
.agent-price {
  color: var(--ink);
  font-size: 15px;
  font-weight: 800;
  font-variant-numeric: tabular-nums;
  letter-spacing: -.01em;
}
.agent-item-sub {
  display: block;
  margin-top: 4px;
  color: var(--ink-mute);
  font-size: 12px;
  line-height: 1.6;
}
.agent-item-sub.is-clamp {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.agent-item-dim { color: var(--ink-mute); font-size: 12px; font-variant-numeric: tabular-nums; }
.agent-item-tags { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 8px; }
.agent-item-link {
  display: block;
  margin-top: 8px;
  color: var(--ink);
  font-size: 12px;
  font-weight: 600;
  text-decoration: underline;
  text-decoration-color: var(--lime);
  text-decoration-thickness: 2px;
  text-underline-offset: 3px;
}

.agent-mini-chip {
  display: inline-flex;
  align-items: center;
  flex: 0 0 auto;
  padding: 1px 7px;
  border: 1.5px solid var(--ink);
  border-radius: 0;
  background: var(--lime);
  color: var(--ink);
  font-size: 11px;
  font-weight: 700;
  line-height: 1.6;
  letter-spacing: .02em;
  white-space: nowrap;
}
.agent-mini-chip.is-plain {
  border-color: var(--line-2);
  background: var(--ink-1);
  color: var(--ink-mute);
}
.agent-mini-chip.is-lime { background: var(--lime); color: var(--ink); }
.agent-mini-chip.is-danger {
  border-color: var(--danger);
  background: var(--ink-1);
  color: var(--danger);
}

.agent-coupon {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px;
}
.agent-coupon + .agent-coupon { border-top: 1px solid var(--line); }
.agent-coupon-amount {
  flex: 0 0 auto;
  min-width: 48px;
  color: var(--ink);
  font-size: 24px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
}
.agent-coupon-amount small { font-size: 12px; margin-right: 1px; font-weight: 700; }
.agent-coupon-main { flex: 1 1 auto; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.agent-coupon-threshold { color: var(--ink-soft); font-size: 13px; }

.agent-quote { padding: 12px; }
.agent-quote-title { color: var(--ink); font-size: 14px; font-weight: 600; }
.agent-quote-meta { margin-top: 4px; color: var(--ink-mute); font-size: 12px; }
.agent-quote-lines { margin-top: 8px; padding-top: 8px; border-top: 1px dashed var(--line-2); }
.agent-quote-lines > div {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding: 2px 0;
  color: var(--ink-soft);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.agent-quote-lines > div > span:last-child { font-weight: 600; }
.agent-quote-lines .is-total {
  margin-top: 4px;
  padding-top: 8px;
  border-top: 1px solid var(--line);
  color: var(--ink);
  font-size: 14px;
  font-weight: 700;
}
.agent-quote-lines .is-total b {
  color: var(--ink);
  font-size: 22px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.02em;
}
.agent-quote-badges { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }

.agent-card-note {
  margin: 8px 0 0;
  padding: 0 12px 12px;
  color: var(--ink-soft);
  font-size: 12px;
  line-height: 1.7;
}
.agent-card-note.is-dim { color: var(--ink-mute); }
.agent-quote .agent-card-note { padding: 0; }

.agent-voucher { padding: 12px; }
.agent-voucher-label { color: var(--ink); font-size: 14px; font-weight: 600; }
.agent-link-btn {
  margin: 8px 0 0;
  padding: 0;
  border: none;
  background: none;
  color: var(--ink);
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: 600;
  text-decoration: underline;
  text-decoration-color: var(--lime);
  text-decoration-thickness: 2px;
  text-underline-offset: 3px;
  cursor: pointer;
}
.agent-link-btn:hover { background: var(--lime); }
</style>
