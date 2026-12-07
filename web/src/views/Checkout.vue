<script setup>
import { ref, computed, watch, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'
import { fetchAllPages } from '../composables/usePagedList'

const route = useRoute()
const router = useRouter()

const loading = ref(true)
const submitting = ref(false)
const product = ref(null)
const coupons = ref([])
const quantity = ref(1)
const selectedCouponId = ref(null)

/* 幂等键：本页生命周期内不变。下单失败时后端会把认领释放掉，
   所以「改了数量再提交」复用同一个也不会出错单；成功后再进来是新页面、新键。 */
const requestId = ref(genId())

function genId() {
  if (globalThis.crypto?.randomUUID) return globalThis.crypto.randomUUID()
  return 'req-' + Date.now() + '-' + Math.random().toString(16).slice(2, 10)
}

const maxQuantity = computed(() => Math.min(9, product.value?.stock ?? 1))

const originalAmount = computed(() =>
  product.value ? Number(product.value.salePrice) * quantity.value : 0
)

/* 每张券先算一遍「现在能不能用 + 为什么不能」，只用于展示；
   最终能不能用由服务端的条件 UPDATE 决定。 */
const couponViews = computed(() =>
  coupons.value.map((c) => ({ coupon: c, reason: unusableReason(c) }))
)

const usableCount = computed(() => couponViews.value.filter((v) => !v.reason).length)

const selectedCoupon = computed(() => {
  const hit = couponViews.value.find((v) => v.coupon.id === selectedCouponId.value)
  return hit && !hit.reason ? hit.coupon : null
})

const discountAmount = computed(() =>
  selectedCoupon.value ? Math.min(Number(selectedCoupon.value.discountAmount), originalAmount.value) : 0
)

const payAmount = computed(() => Math.max(0, originalAmount.value - discountAmount.value))

function unusableReason(c) {
  if (c.status !== 0) return '已使用'
  if (!c.expireAt || new Date(String(c.expireAt)) <= new Date()) return '已过期'
  if (c.merchantId != null && String(c.merchantId) !== String(product.value?.merchantId)) {
    return c.merchantName ? `仅限「${c.merchantName}」使用` : '不适用此商家'
  }
  const gap = Number(c.thresholdAmount) - originalAmount.value
  if (gap > 0) return '差 ¥' + gap.toFixed(2) + ' 可用'
  return null
}

/* 券名和适用商家由后端从模板 / 商家表回填；模板被删时退回按面额拼一个名字。 */
function couponName(c) {
  if (c.title) return c.title
  return `满 ${Number(c.thresholdAmount)} 减 ${Number(c.discountAmount)} 券`
}

function couponScope(c) {
  if (c.merchantId == null) return '平台通用'
  return c.merchantName ? `仅限「${c.merchantName}」` : '仅限指定门店'
}

function pickCoupon(id) {
  selectedCouponId.value = id
}

watch(quantity, () => {
  // 数量改小了，原来选的券可能不够门槛了
  const picked = coupons.value.find((c) => c.id === selectedCouponId.value)
  if (picked && unusableReason(picked)) selectedCouponId.value = null
})

async function loadProduct() {
  const fresh = await api.product(route.params.productId)
  product.value = fresh
  if (quantity.value > maxQuantity.value) quantity.value = Math.max(1, maxQuantity.value)
}

async function load() {
  loading.value = true
  try {
    // 券必须取齐：只拿第一页会让「可用券」少几张，用户不知道自己还有券可用
    const [p, c] = await Promise.all([
      api.product(route.params.productId),
      fetchAllPages((page, size) => api.myCoupons({ page, size }))
    ])
    product.value = p
    coupons.value = c
  } catch (e) {
    product.value = null
  } finally {
    loading.value = false
  }
}

async function submit() {
  if (!product.value || submitting.value) return
  submitting.value = true
  try {
    await api.createOrder({
      productId: product.value.id,
      quantity: quantity.value,
      userCouponId: selectedCouponId.value || undefined,
      requestId: requestId.value
    })
    ElMessage.success('下单成功，15 分钟内完成支付')
    router.replace('/orders')
  } catch (e) {
    // 库存被人抢走了：把最新的库存拉回来，别让用户对着旧数字反复点
    if (/库存/.test(e.message || '')) {
      try { await loadProduct() } catch { /* 已经提示过了 */ }
    }
  } finally {
    submitting.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="page ck-page">
    <header class="page-head">
      <button type="button" class="btn-text ck-back" @click="router.back()">← 返回</button>
      <h1>确认<span class="accent-text">订单</span></h1>
      <p class="page-sub">核对套餐、数量与优惠券；提交后 15 分钟内完成支付。</p>
    </header>

    <PageState :loading="loading" :empty="!product" empty-text="套餐不存在或已下架">
      <div class="ck-grid">
        <div class="ck-main">
          <section class="panel ck-product">
            <p class="eyebrow">套餐</p>
            <h2 class="ck-product-title">{{ product.title }}</h2>
            <p class="ck-product-desc">{{ product.description }}</p>

            <div class="ck-product-foot">
              <div class="ck-price-group">
                <span class="p-price"><small>¥</small>{{ Number(product.salePrice).toFixed(2) }}</span>
                <span class="p-origin">¥{{ Number(product.originalPrice).toFixed(2) }}</span>
              </div>
              <span class="chip" :class="{ 'chip-plain': product.stock <= 0 }">
                {{ product.stock > 0 ? '余 ' + product.stock + ' 份' : '售罄' }}
              </span>
            </div>
          </section>

          <section class="panel ck-block">
            <div class="ck-block-head">
              <h3>购买数量</h3>
              <span class="ck-hint">当前 {{ quantity }} 份，小计 ¥{{ originalAmount.toFixed(2) }}</span>
            </div>
            <div class="ck-row">
              <span class="ck-label">份数</span>
              <div class="ck-stepper">
                <button type="button" aria-label="减少数量" :disabled="quantity <= 1" @click="quantity--">−</button>
                <span>{{ quantity }}</span>
                <button type="button" aria-label="增加数量" :disabled="quantity >= maxQuantity" @click="quantity++">＋</button>
              </div>
            </div>
          </section>

          <section class="panel ck-block">
            <div class="ck-block-head">
              <h3>优惠券</h3>
              <span class="ck-hint">{{ usableCount }} 张可用于本单</span>
            </div>

            <div class="ck-coupons">
              <button type="button" class="ck-coupon" :class="{ on: !selectedCouponId }"
                      @click="pickCoupon(null)">
                <span class="ck-radio" :class="{ on: !selectedCouponId }"></span>
                <span class="ck-coupon-plain">不使用优惠券</span>
              </button>

              <button v-for="v in couponViews" :key="v.coupon.id" type="button" class="ck-coupon"
                      :class="{ on: selectedCouponId === v.coupon.id, off: !!v.reason }"
                      :disabled="!!v.reason"
                      @click="pickCoupon(v.coupon.id)">
                <span class="ck-radio" :class="{ on: selectedCouponId === v.coupon.id }"></span>
                <span class="ck-coupon-main">
                  <b>¥{{ Number(v.coupon.discountAmount).toFixed(0) }}</b>
                  <span class="ck-coupon-text">
                    <span class="ck-coupon-name">{{ couponName(v.coupon) }}</span>
                    <span class="ck-coupon-sub">
                      满 {{ Number(v.coupon.thresholdAmount).toFixed(0) }} 可用 · {{ couponScope(v.coupon) }}
                    </span>
                  </span>
                </span>
                <span class="ck-coupon-note">{{ v.reason || '至 ' + String(v.coupon.expireAt).slice(0, 10) }}</span>
              </button>

              <p v-if="!couponViews.length" class="ck-empty">
                还没有优惠券，去「优惠券」页领一张再来。
              </p>
            </div>
          </section>
        </div>

        <aside class="ck-aside">
          <div class="panel ck-summary">
            <h3 class="ck-summary-title">金额明细</h3>

            <div class="ck-line"><span>原价</span><span>¥{{ originalAmount.toFixed(2) }}</span></div>
            <div class="ck-line">
              <span>优惠</span>
              <span :class="{ 'is-discount': discountAmount }">−¥{{ discountAmount.toFixed(2) }}</span>
            </div>

            <div class="ck-total">
              <span>应付</span>
              <b>¥{{ payAmount.toFixed(2) }}</b>
            </div>

            <button class="btn-primary ck-submit"
                    :disabled="submitting || product.stock <= 0" @click="submit">
              {{ product.stock <= 0 ? '已售罄' : submitting ? '提交中…' : '提交订单' }}
            </button>

            <p class="ck-note">下单后 15 分钟内未支付会自动关闭，库存与优惠券一并退回。</p>
          </div>
        </aside>
      </div>
    </PageState>
  </div>
</template>

<style scoped>
/* ---------- 页头 ---------- */
.page-head {
  padding: 0 0 24px;
  border-bottom: 2px solid var(--ink);
  margin-bottom: 24px;
}
.ck-back {
  padding: 0 0 4px;
  margin-bottom: 8px;
  color: var(--ink-mute);
}
.page-head h1 {
  margin: 0;
  font-size: clamp(32px, 4vw, 44px);
  line-height: 1.12;
  letter-spacing: -.01em;
}
.page-sub {
  margin: 8px 0 0;
  max-width: 640px;
  color: var(--ink-mute);
  font-size: 15px;
  line-height: 1.8;
}

/* ---------- 布局 ---------- */
.ck-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 360px;
  gap: 24px;
  align-items: start;
}

/* ---------- 套餐 ---------- */
.ck-product { padding: 24px; }
.ck-product-title {
  margin: 12px 0 0;
  font-size: 28px;
  line-height: 1.35;
  letter-spacing: .01em;
}
.ck-product-desc {
  margin: 12px 0 0;
  color: var(--ink-soft);
  font-size: 14px;
  line-height: 1.9;
}
.ck-product-foot {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-top: 20px;
  padding-top: 20px;
  border-top: 2px solid var(--ink);
}
.ck-price-group {
  display: flex;
  align-items: baseline;
  gap: 12px;
  flex-wrap: wrap;
}

/* ---------- 分块 ---------- */
.ck-block {
  padding: 20px 24px;
  margin-top: 16px;
}
.ck-block-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.ck-block-head h3 {
  margin: 0;
  font-size: 18px;
  letter-spacing: .02em;
}
.ck-hint {
  font-size: 13px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.ck-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}
.ck-label {
  font-size: 14px;
  color: var(--ink-soft);
}

.ck-stepper {
  display: inline-flex;
  align-items: center;
  flex: 0 0 auto;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.ck-stepper button {
  width: 32px;
  height: 32px;
  border: 0;
  background: transparent;
  color: var(--ink);
  font-size: 16px;
  line-height: 1;
  cursor: pointer;
  transition: background .16s ease;
}
.ck-stepper button:hover:not(:disabled) { background: var(--lime); }
.ck-stepper button[disabled] { opacity: .3; cursor: not-allowed; }
.ck-stepper span {
  min-width: 40px;
  border-left: 2px solid var(--ink);
  border-right: 2px solid var(--ink);
  line-height: 28px;
  text-align: center;
  font-size: 14px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

/* ---------- 优惠券 ---------- */
.ck-coupons {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.ck-coupon {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  padding: 12px 16px;
  border: 2px solid var(--line-2);
  border-radius: 0;
  background: var(--ink-1);
  color: var(--ink);
  font-family: var(--font-sans);
  font-size: 14px;
  text-align: left;
  cursor: pointer;
  transition: border-color .16s ease, background .16s ease;
}
.ck-coupon:hover:not(:disabled) {
  border-color: var(--ink);
  background: var(--ink-3);
}
.ck-coupon.on {
  border-color: var(--ink);
  background: var(--lime-soft);
  box-shadow: inset 4px 0 0 var(--ink);
}
.ck-coupon.off { opacity: .45; cursor: not-allowed; }

.ck-radio {
  width: 16px;
  height: 16px;
  flex: 0 0 16px;
  position: relative;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.ck-radio.on { background: var(--ink); }
.ck-radio.on::after {
  content: "";
  position: absolute;
  left: 3px;
  top: 3px;
  width: 6px;
  height: 6px;
  background: var(--lime);
}

.ck-coupon-plain { font-weight: 600; }
.ck-coupon-main {
  display: flex;
  align-items: center;
  gap: 12px;
  flex: 1 1 auto;
  min-width: 0;
}
.ck-coupon-main b {
  flex: 0 0 auto;
  font-size: 20px;
  font-weight: 800;
  font-variant-numeric: tabular-nums;
}
.ck-coupon-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.ck-coupon-name {
  font-size: 14px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.ck-coupon-sub {
  font-size: 12px;
  color: var(--ink-mute);
}
.ck-coupon-note {
  flex: 0 0 auto;
  max-width: 40%;
  font-size: 12px;
  color: var(--ink-mute);
  text-align: right;
  line-height: 1.5;
}
.ck-empty {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--ink-mute);
}

/* ---------- 金额 ---------- */
.ck-summary {
  position: sticky;
  top: 88px;
  padding: 24px;
}
.ck-summary-title {
  margin: 0 0 16px;
  font-size: 20px;
  letter-spacing: .02em;
}
.ck-line {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding: 8px 0;
  border-bottom: 1px solid var(--line);
  font-size: 14px;
  color: var(--ink-soft);
}
.ck-line > span:last-child {
  text-align: right;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.ck-line .is-discount { color: var(--ok); }
.ck-total {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  margin-top: 16px;
  padding-top: 16px;
  border-top: 2px solid var(--ink);
  font-size: 15px;
  font-weight: 700;
}
.ck-total b {
  padding: 2px 8px;
  background: var(--lime);
  font-size: 32px;
  line-height: 1.1;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
}
.ck-submit {
  width: 100%;
  margin-top: 24px;
  padding: 13px 22px;
  font-size: 16px;
}
.ck-note {
  margin: 16px 0 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--ink-mute);
}

@media (max-width: 900px) {
  .ck-grid { grid-template-columns: 1fr; }
  .ck-summary { position: static; }
}
@media (max-width: 640px) {
  .page-head { align-items: flex-start; }
  .ck-product { padding: 20px; }
  .ck-product-title { font-size: 24px; }
  .ck-block { padding: 16px 20px; }
  .ck-summary { padding: 20px; }
  .ck-coupon {
    flex-wrap: wrap;
    row-gap: 8px;
  }
  .ck-coupon-note {
    max-width: none;
    width: 100%;
    text-align: left;
    padding-left: 28px;
  }
  .ck-total b { font-size: 28px; }
}
</style>
