<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api, cartApi, orderApi } from '../api'
import { cart } from '../store/cart'
import PageState from '../components/PageState.vue'
import { fetchAllPages } from '../composables/usePagedList'

const route = useRoute()
const router = useRouter()
// 以路由参数为准：购物车页跳过来时 merchantId 一定是同一个商家的组
const merchantId = route.params.merchantId

const loading = ref(true)
const loadFailed = ref(false)
const group = ref(null)
const coupons = ref([])
const couponsLoading = ref(true)
const selectedCouponId = ref(null)
const quote = ref(null)
const quoting = ref(false)
const quoteFailed = ref(false)
const submitting = ref(false)
let quoteSeq = 0

/* 幂等键：本页生命周期内不变。下单失败时后端会释放认领，改券后重试复用同一个键也不会出重单；
   成功后再进来是新页面、新键。 */
const requestId = ref(genId())

function genId() {
  if (globalThis.crypto?.randomUUID) return globalThis.crypto.randomUUID()
  return 'req-' + Date.now() + '-' + Math.random().toString(16).slice(2, 10)
}

const money = (v) => Number(v || 0).toFixed(2)

const items = computed(() => (group.value?.items || [])
  .map((i) => ({ productId: i.productId, quantity: Number(i.quantity) })))

const isOpen = computed(() => Number(group.value?.openStatus) === 1)

const localOriginalAmount = computed(() => {
  if (!group.value) return 0
  const total = Number(group.value.totalAmount)
  if (Number.isFinite(total)) return total
  return (group.value.items || []).reduce(
    (sum, i) => sum + Number(i.price || 0) * Number(i.quantity || 0),
    0
  )
})

// 报价接口是金额的唯一依据；还没回来时先用购物车金额垫着，避免空白闪烁
const originalAmount = computed(() => {
  const quoted = Number(quote.value?.originalAmount)
  return Number.isFinite(quoted) ? quoted : localOriginalAmount.value
})
const discountAmount = computed(() => Number(quote.value?.discountAmount) || 0)
const payAmount = computed(() => {
  const pay = Number(quote.value?.payAmount)
  return Number.isFinite(pay) ? pay : Math.max(0, originalAmount.value - discountAmount.value)
})
// inStock 按 boolean 契约使用；这里同时兼容后端可能返回的 0/1
const inStock = computed(() => {
  const value = quote.value?.inStock
  return !(value === false || value === 0 || value === '0' || value === 'false')
})
const couponReason = computed(() => quote.value?.couponReason || '')
const totalItems = computed(() => {
  const total = Number(group.value?.totalQuantity)
  if (Number.isFinite(total)) return total
  return items.value.reduce((sum, i) => sum + (Number(i.quantity) || 0), 0)
})

/* 券的可用性先在本地过滤：/coupons/mine 不带商家/金额参数，
   这里按当前商家 + 购物车原价算门槛，最终能不能用仍由 quote 校验。 */
const couponViews = computed(() => coupons.value.map((c) => ({ coupon: c, reason: unusableReason(c) })))
const usableCount = computed(() => couponViews.value.filter((v) => !v.reason).length)

const canSubmit = computed(() => !!group.value && isOpen.value
  && !!quote.value && inStock.value && !quoting.value && !submitting.value)

function unusableReason(c) {
  if (c.status !== 0) return '已使用'
  if (!c.expireAt || new Date(String(c.expireAt)) <= new Date()) return '已过期'
  if (c.merchantId != null && String(c.merchantId) !== String(merchantId)) {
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

/** 超过库存只提示，不把菜品藏掉；真正的库存校验由 quote.inStock 兜底 */
function stockWarning(item) {
  const stock = Number(item.stock)
  const quantity = Number(item.quantity)
  if (!Number.isFinite(stock) || quantity <= stock) return ''
  return stock > 0 ? `库存仅剩 ${stock} 件` : '已售罄'
}

async function fetchCartGroup() {
  const data = await cartApi.list()
  const groups = Array.isArray(data?.groups) ? data.groups : []
  group.value = groups.find((g) => String(g.merchantId) === String(merchantId)) || null
  // 顺手把导航角标对齐到这次拿到的总件数
  if (data && Number.isFinite(Number(data.totalQuantity))) {
    cart.count = Math.max(0, Number(data.totalQuantity))
  }
}

async function loadCoupons() {
  couponsLoading.value = true
  try {
    // 券必须取齐：只拿第一页会让可用券少几张
    coupons.value = await fetchAllPages((page, size) => api.myCoupons({ page, size }))
  } catch {
    // 券加载失败不挡结算：没有券也能下单，request 已提示
    coupons.value = []
  } finally {
    couponsLoading.value = false
  }
}

async function load() {
  loading.value = true
  loadFailed.value = false
  try {
    await fetchCartGroup()
  } catch {
    group.value = null
    loadFailed.value = true
    loading.value = false
    return
  }
  loading.value = false
  if (!group.value) return

  cart.refresh()
  loadCoupons()
  if (!isOpen.value) return
  loadQuote()
}

/** 只重新取购物车组，不动整页 loading；用于下单失败后同步最新库存/金额 */
async function refreshGroupOnly() {
  try {
    await fetchCartGroup()
  } catch {
    // 已提示
  }
}

/**
 * 报价：items 固定来自购物车组，券选择变化时重新调用。
 * 券没被采纳时清掉选中项，避免「界面选着券、实际没抵扣」的错觉；
 * 原因优先用后端 couponReason，其次用兜底文案。
 */
async function loadQuote() {
  if (!group.value) return
  const seq = ++quoteSeq
  const pickedId = selectedCouponId.value
  quoting.value = true
  quoteFailed.value = false
  try {
    const q = await orderApi.cartQuote({
      merchantId: group.value.merchantId,
      items: items.value,
      userCouponId: pickedId || undefined
    })
    if (seq !== quoteSeq) return
    quote.value = q
    if (pickedId && !q?.couponApplied) {
      selectedCouponId.value = null
      ElMessage.warning(q?.couponReason || '该优惠券不适用于本单')
    }
  } catch {
    if (seq === quoteSeq) {
      quoteFailed.value = true
      // 选券后的报价失败：不能继续显示上一张券的优惠金额，清空后由用户重试
      if (pickedId) {
        selectedCouponId.value = null
        quote.value = null
      }
    }
  } finally {
    if (seq === quoteSeq) quoting.value = false
  }
}

function pickCoupon(id) {
  if (quoting.value || submitting.value) return
  if (selectedCouponId.value === id) return
  selectedCouponId.value = id
  loadQuote()
}

async function submit() {
  if (!group.value || submitting.value || quoting.value) return
  if (!isOpen.value) {
    ElMessage.warning('商家当前休息中，暂不可下单')
    return
  }
  if (!quote.value) {
    ElMessage.warning(quoteFailed.value ? '价格核算失败，请先重试' : '价格核算中，请稍候')
    return
  }
  if (!inStock.value) {
    ElMessage.warning('部分菜品库存不足，请回购物车调整数量')
    return
  }

  submitting.value = true
  try {
    const order = await orderApi.cartCreate({
      merchantId: group.value.merchantId,
      items: items.value,
      userCouponId: selectedCouponId.value || undefined,
      requestId: requestId.value,
      expectedOriginalAmount: Number(quote.value.originalAmount),
      expectedDiscountAmount: Number(quote.value.discountAmount),
      expectedPayAmount: Number(quote.value.payAmount)
    })

    ElMessage.success('下单成功，15 分钟内完成支付')
    // 订单已经创建：清车失败不能挡住去支付，请求层会提示失败原因
    try {
      await cartApi.clear(group.value.merchantId)
    } catch { /* 已提示 */ }
    cart.refresh()

    if (order?.orderNo) router.replace('/pay/' + encodeURIComponent(order.orderNo))
    else router.replace('/orders')
  } catch (e) {
    // 后端用 expected* 校验「用户看到的金额」：金额/库存/券变了就重新报价，让用户确认新数字
    if (/金额|价格|库存|变化|券/.test(e.message || '')) {
      await refreshGroupOnly()
      if (group.value && isOpen.value) await loadQuote()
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
      <button class="btn-ghost" @click="router.push('/cart')">返回购物车</button>
      <span class="dim">确认订单</span>
    </div>

    <div v-if="loadFailed && !loading" class="cc-error panel">
      <p>结算信息加载失败，请检查网络后重试</p>
      <button class="btn-ghost btn-sm" @click="load">重新加载</button>
    </div>

    <PageState v-else :loading="loading" :empty="!loading && !group" empty-text="该商家购物车为空">
      <template v-if="group">
        <div v-if="!isOpen" class="cc-notice is-warn">
          {{ group.merchantName || '商家' }}当前休息中，暂不可下单。可以先去逛逛其它商家，或稍后再来。
        </div>

        <div class="cc-grid">
          <div>
            <section class="panel" style="padding:28px">
              <p class="eyebrow">Cart Checkout</p>
              <div class="cc-merchant">
                <h1 style="font-size:26px;margin:12px 0 0">{{ group.merchantName || '商家' }}</h1>
                <span class="chip" :class="{ 'chip-plain': !isOpen }">
                  {{ Number(group.openStatus) === 1 ? '营业中' : (Number(group.openStatus) === 2 ? '已停业' : '待开业') }}
                </span>
              </div>
              <p class="muted" style="margin-top:10px">
                共 {{ totalItems }} 件，菜品与数量以购物车为准。
              </p>

              <ul class="cc-items">
                <li v-for="item in group.items" :key="item.cartItemId || item.productId" class="cc-item">
                  <div class="cc-item-main">
                    <span class="cc-item-title">{{ item.productTitle }}</span>
                    <span v-if="stockWarning(item)" class="cc-stock-warn">{{ stockWarning(item) }}</span>
                    <span class="cc-item-price">¥{{ money(item.price) }} × {{ item.quantity }}</span>
                  </div>
                  <span class="cc-item-amount">¥{{ money(item.amount) }}</span>
                </li>
              </ul>
            </section>

            <section v-if="isOpen" class="panel" style="padding:24px;margin-top:18px">
              <div style="display:flex;align-items:baseline;justify-content:space-between">
                <h3 style="font-size:15px;margin:0">优惠券</h3>
                <span class="dim">{{ couponsLoading ? '加载中…' : usableCount + ' 张可用于本单' }}</span>
              </div>

              <div class="cc-coupons">
                <button type="button" class="cc-coupon" :class="{ on: !selectedCouponId }"
                        :disabled="quoting || submitting" @click="pickCoupon(null)">
                  <span class="cc-radio" :class="{ on: !selectedCouponId }"></span>
                  <span>不使用优惠券</span>
                </button>

                <button v-for="v in couponViews" :key="v.coupon.id" type="button" class="cc-coupon"
                        :class="{ on: selectedCouponId === v.coupon.id, off: !!v.reason }"
                        :disabled="!!v.reason || quoting || submitting"
                        @click="pickCoupon(v.coupon.id)">
                  <span class="cc-radio" :class="{ on: selectedCouponId === v.coupon.id }"></span>
                  <span class="cc-coupon-main">
                    <b>¥{{ Number(v.coupon.discountAmount).toFixed(0) }}</b>
                    <span class="cc-coupon-text">
                      <span class="cc-coupon-name">{{ couponName(v.coupon) }}</span>
                      <span class="cc-coupon-sub">
                        满 {{ Number(v.coupon.thresholdAmount).toFixed(0) }} 可用 · {{ couponScope(v.coupon) }}
                      </span>
                    </span>
                  </span>
                  <span class="dim cc-coupon-note">{{ v.reason || '至 ' + String(v.coupon.expireAt).slice(0, 10) }}</span>
                </button>

                <p v-if="!couponsLoading && !couponViews.length" class="dim" style="margin:16px 0 0">
                  还没有优惠券，去「优惠券」页领一张再来。
                </p>
                <p v-if="couponReason" class="cc-coupon-reason">{{ couponReason }}</p>
              </div>
            </section>
          </div>

          <aside>
            <div class="panel" style="padding:26px;position:sticky;top:88px">
              <p class="eyebrow">Summary</p>

              <div class="cc-line"><span>原价</span><span>¥{{ money(originalAmount) }}</span></div>
              <div class="cc-line">
                <span>优惠</span>
                <span :style="{ color: discountAmount ? 'var(--ok)' : 'var(--text-3)' }">
                  −¥{{ money(discountAmount) }}
                </span>
              </div>
              <div class="cc-line">
                <span>库存</span>
                <span :style="{ color: quote && !inStock ? 'var(--danger)' : 'var(--text-2)' }">
                  {{ isOpen ? (quote ? (inStock ? '充足' : '部分不足') : '核算中') : '暂不可下单' }}
                </span>
              </div>

              <div class="hairline" style="margin:18px 0"></div>

              <div class="cc-line cc-total">
                <span>应付</span>
                <b>¥{{ money(payAmount) }}</b>
              </div>

              <p v-if="quoting" class="cc-quote-state">价格核算中…</p>
              <p v-else-if="quoteFailed" class="cc-quote-state is-error">
                价格核算失败，请
                <button type="button" class="btn-text cc-retry" @click="loadQuote">重试</button>
              </p>
              <p v-else-if="quote && !inStock" class="cc-quote-state is-error">
                部分菜品库存不足，请回购物车调整数量
              </p>

              <button class="btn-gold" style="width:100%;margin-top:22px;padding:13px 22px"
                      :disabled="!canSubmit || quoteFailed" @click="submit">
                {{
                  !isOpen ? '商家休息中'
                    : submitting ? '提交中…'
                      : quoting ? '核算中…'
                        : quoteFailed ? '请先重试报价'
                          : !quote ? '待核算'
                            : !inStock ? '库存不足'
                              : '提交订单'
                }}
              </button>

              <p class="dim" style="margin-top:16px;line-height:1.9">
                下单后 15 分钟内未支付会自动关闭；支付成功后购物车中的该商家菜品会被清空。
              </p>
            </div>
          </aside>
        </div>
      </template>
    </PageState>

    <div v-if="!loading && !loadFailed && !group" class="cc-empty-action">
      <button class="btn-gold" @click="router.push('/cart')">返回购物车</button>
    </div>
  </div>
</template>

<style scoped>
.cc-error {
  padding: 28px;
  text-align: center;
}
.cc-error p {
  margin: 0 0 16px;
  color: var(--danger);
  font-size: 13px;
  letter-spacing: .04em;
}

.cc-notice {
  margin-bottom: 18px;
  padding: 14px 18px;
  border-radius: var(--r-md);
  border: 1px solid var(--line-2);
  background: rgba(201, 162, 39, .06);
  color: var(--text-2);
  font-size: 12.5px;
  line-height: 1.8;
}
.cc-notice.is-warn {
  border-color: rgba(217, 83, 79, .32);
  background: rgba(217, 83, 79, .07);
  color: var(--danger);
}

.cc-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 22px;
  align-items: start;
}

.cc-merchant {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.cc-items {
  list-style: none;
  margin: 20px 0 0;
  padding: 0;
  border-top: 1px solid var(--line);
}
.cc-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 14px 0;
  border-bottom: 1px solid rgba(255, 255, 255, .05);
}
.cc-item:last-child { border-bottom: none; }
.cc-item-main {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
  min-width: 0;
}
.cc-item-title {
  font-family: var(--font-serif);
  font-size: 14.5px;
  letter-spacing: .03em;
}
.cc-item-price { font-size: 12px; color: var(--text-3); }
.cc-stock-warn {
  padding: 1px 8px;
  border-radius: 999px;
  border: 1px solid rgba(217, 83, 79, .32);
  background: rgba(217, 83, 79, .08);
  color: var(--danger);
  font-size: 10.5px;
}
.cc-item-amount {
  flex: 0 0 auto;
  font-family: var(--font-serif);
  font-size: 17px;
  color: var(--gold-4);
}

.cc-coupons { display: flex; flex-direction: column; gap: 10px; margin-top: 16px; }
.cc-coupon {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  border-radius: var(--r-md);
  border: 1px solid var(--line);
  background: rgba(255, 255, 255, .02);
  color: var(--text-1);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  transition: border-color .2s ease, background .2s ease;
}
.cc-coupon:hover:not(:disabled) { border-color: var(--line-2); background: rgba(201, 162, 39, .05); }
.cc-coupon.on { border-color: var(--gold-3); background: rgba(201, 162, 39, .10); }
.cc-coupon.off { opacity: .45; cursor: not-allowed; }
.cc-coupon:disabled { cursor: not-allowed; }

.cc-radio {
  width: 14px;
  height: 14px;
  flex: 0 0 14px;
  border-radius: 50%;
  border: 1px solid var(--line-2);
}
.cc-radio.on {
  border-color: var(--gold-3);
  background: radial-gradient(circle, var(--gold-3) 0 40%, transparent 46%);
}

.cc-coupon-main { display: flex; align-items: center; gap: 12px; flex: 1; min-width: 0; }
.cc-coupon-main b {
  font-family: var(--font-serif);
  font-size: 18px;
  color: var(--gold-4);
  flex: 0 0 auto;
}
.cc-coupon-text { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
.cc-coupon-name {
  color: var(--text-1);
  font-size: 13px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.cc-coupon-sub { color: var(--text-3); font-size: 12px; }
.cc-coupon-note { flex: 0 0 auto; text-align: right; }
.cc-coupon-reason {
  margin: 4px 0 0;
  color: var(--danger);
  font-size: 12px;
  line-height: 1.7;
}

.cc-line {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding: 7px 0;
  font-size: 13px;
  color: var(--text-2);
}
.cc-total { font-size: 14px; color: var(--text-1); }
.cc-total b {
  font-family: var(--font-serif);
  font-size: 30px;
  color: var(--gold-4);
}

.cc-quote-state {
  margin: 14px 0 0;
  color: var(--text-3);
  font-size: 12px;
  line-height: 1.7;
}
.cc-quote-state.is-error { color: var(--danger); }
.cc-retry {
  padding: 0 2px;
  color: var(--gold-4);
  font-size: 12px;
}

.cc-empty-action {
  margin-top: -22px;
  padding-bottom: 20px;
  text-align: center;
}

@media (max-width: 900px) {
  .cc-grid { grid-template-columns: 1fr; }
}
</style>
