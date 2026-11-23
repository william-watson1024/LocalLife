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
  <div class="page">
    <div style="display:flex;align-items:center;gap:14px;margin-bottom:26px">
      <button class="btn-ghost" @click="router.back()">返回</button>
      <span class="dim">确认订单</span>
    </div>

    <PageState :loading="loading" :empty="!product" empty-text="套餐不存在或已下架">
      <div class="ck-grid">
        <div>
          <section class="panel" style="padding:28px">
            <p class="eyebrow">Package</p>
            <h1 style="font-size:26px;margin:12px 0 0">{{ product.title }}</h1>
            <p class="muted" style="margin-top:10px;line-height:1.9">{{ product.description }}</p>

            <div style="display:flex;align-items:flex-end;gap:14px;margin-top:22px">
              <span class="p-price"><small>¥</small>{{ Number(product.salePrice).toFixed(2) }}</span>
              <span class="p-origin">¥{{ Number(product.originalPrice).toFixed(2) }}</span>
              <span class="chip" :class="{ 'chip-plain': product.stock <= 0 }" style="margin-left:auto">
                {{ product.stock > 0 ? '余 ' + product.stock : '售罄' }}
              </span>
            </div>
          </section>

          <section class="panel" style="padding:24px;margin-top:18px">
            <div class="ck-row">
              <span class="ck-label">购买数量</span>
              <div class="ck-stepper">
                <button type="button" :disabled="quantity <= 1" @click="quantity--">−</button>
                <span>{{ quantity }}</span>
                <button type="button" :disabled="quantity >= maxQuantity" @click="quantity++">＋</button>
              </div>
            </div>
          </section>

          <section class="panel" style="padding:24px;margin-top:18px">
            <div style="display:flex;align-items:baseline;justify-content:space-between">
              <h3 style="font-size:15px;margin:0">优惠券</h3>
              <span class="dim">{{ usableCount }} 张可用于本单</span>
            </div>

            <div class="ck-coupons">
              <button type="button" class="ck-coupon" :class="{ on: !selectedCouponId }"
                      @click="pickCoupon(null)">
                <span class="ck-radio" :class="{ on: !selectedCouponId }"></span>
                <span>不使用优惠券</span>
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
                <span class="dim ck-coupon-note">{{ v.reason || '至 ' + String(v.coupon.expireAt).slice(0, 10) }}</span>
              </button>

              <p v-if="!couponViews.length" class="dim" style="margin:16px 0 0">
                还没有优惠券，去「优惠券」页领一张再来。
              </p>
            </div>
          </section>
        </div>

        <aside>
          <div class="panel" style="padding:26px;position:sticky;top:88px">
            <p class="eyebrow">Summary</p>

            <div class="ck-line"><span>原价</span><span>¥{{ originalAmount.toFixed(2) }}</span></div>
            <div class="ck-line">
              <span>优惠</span>
              <span :style="{ color: discountAmount ? 'var(--ok)' : 'var(--text-3)' }">
                −¥{{ discountAmount.toFixed(2) }}
              </span>
            </div>

            <div class="hairline" style="margin:18px 0"></div>

            <div class="ck-line ck-total">
              <span>应付</span>
              <b>¥{{ payAmount.toFixed(2) }}</b>
            </div>

            <button class="btn-gold" style="width:100%;margin-top:22px;padding:13px 22px"
                    :disabled="submitting || product.stock <= 0" @click="submit">
              {{ product.stock <= 0 ? '已售罄' : submitting ? '提交中…' : '提交订单' }}
            </button>

            <p class="dim" style="margin-top:16px;line-height:1.9">
              下单后 15 分钟内未支付会自动关闭，库存与优惠券一并退回。
            </p>
          </div>
        </aside>
      </div>
    </PageState>
  </div>
</template>

<style scoped>
.ck-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 22px;
  align-items: start;
}
.ck-row { display: flex; align-items: center; justify-content: space-between; }
.ck-label { font-size: 13px; color: var(--text-2); letter-spacing: .08em; }

.ck-stepper {
  display: inline-flex;
  align-items: center;
  border: 1px solid var(--line-2);
  border-radius: 999px;
  overflow: hidden;
}
.ck-stepper button {
  width: 36px; height: 34px;
  border: none; background: transparent;
  color: var(--gold-4); font-size: 15px; cursor: pointer;
  transition: background .2s ease;
}
.ck-stepper button:hover:not(:disabled) { background: rgba(201, 162, 39, .1); }
.ck-stepper button[disabled] { opacity: .3; cursor: not-allowed; }
.ck-stepper span { min-width: 46px; text-align: center; font-size: 14px; }

.ck-coupons { display: flex; flex-direction: column; gap: 10px; margin-top: 16px; }
.ck-coupon {
  display: flex; align-items: center; gap: 12px;
  padding: 12px 14px;
  border-radius: var(--r-md);
  border: 1px solid var(--line);
  background: rgba(255, 255, 255, .02);
  color: var(--text-1);
  font-size: 13px; text-align: left; cursor: pointer;
  transition: border-color .2s ease, background .2s ease;
}
.ck-coupon:hover:not(:disabled) { border-color: var(--line-2); background: rgba(201, 162, 39, .05); }
.ck-coupon.on { border-color: var(--gold-3); background: rgba(201, 162, 39, .10); }
.ck-coupon.off { opacity: .45; cursor: not-allowed; }

.ck-radio {
  width: 14px; height: 14px; flex: 0 0 14px;
  border-radius: 50%;
  border: 1px solid var(--line-2);
}
.ck-radio.on {
  border-color: var(--gold-3);
  background: radial-gradient(circle, var(--gold-3) 0 40%, transparent 46%);
}

.ck-coupon-main { display: flex; align-items: center; gap: 12px; flex: 1; min-width: 0; }
.ck-coupon-main b { font-family: var(--font-serif); font-size: 18px; color: var(--gold-4); flex: 0 0 auto; }
.ck-coupon-text { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
.ck-coupon-name {
  color: var(--text-1); font-size: 13px;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
}
.ck-coupon-sub { color: var(--text-3); font-size: 12px; }
.ck-coupon-note { flex: 0 0 auto; text-align: right; }

.ck-line {
  display: flex; align-items: baseline; justify-content: space-between;
  padding: 7px 0; font-size: 13px; color: var(--text-2);
}
.ck-total { font-size: 14px; color: var(--text-1); }
.ck-total b { font-family: var(--font-serif); font-size: 30px; color: var(--gold-4); }

@media (max-width: 900px) {
  .ck-grid { grid-template-columns: 1fr; }
}
</style>
