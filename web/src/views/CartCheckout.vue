<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api, cartApi, orderApi } from '../api'
import { cart } from '../store/cart'
import PageState from '../components/PageState.vue'
import { fetchAllPages } from '../composables/usePagedList'
import { splitCheckoutCoupons } from '../composables/couponGroups'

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
// 本单不可用的券默认折叠；已使用的券在 splitCheckoutCoupons 里直接丢弃
const showUnusable = ref(false)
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

/* 券的可用性先在本地过滤：/coupons/mine 不带金额参数，
   这里按当前商家 + 购物车原价算门槛，最终能不能用仍由 quote 校验。 */
const couponGroups = computed(() => splitCheckoutCoupons(coupons.value, {
  merchantId,
  originalAmount: originalAmount.value
}))
const couponViews = computed(() => couponGroups.value.usable)
const unusableViews = computed(() => couponGroups.value.unusable)
const usableCount = computed(() => couponViews.value.length)

const canSubmit = computed(() => !!group.value && isOpen.value
  && !!quote.value && inStock.value && !quoting.value && !submitting.value)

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
    // 券必须取齐：只拿第一页会让可用券少几张。
    // status 不含 2：已使用的券不再展示，不可用的（锁定/过期）由页面折叠。
    coupons.value = await fetchAllPages((page, size) => api.myCoupons({ status: '0,1,3', page, size }))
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
  <div class="page cc-page">
    <header class="page-head">
      <button type="button" class="btn-text cc-back" @click="router.push('/cart')">← 购物车</button>
      <h1>确认<span class="accent-text">订单</span></h1>
    </header>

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
          <div class="cc-main">
            <section class="panel cc-merchant-panel">
              <div class="cc-tag-row">
                <p class="eyebrow">到店自取</p>
                <span class="cc-count">共 {{ totalItems }} 件</span>
              </div>
              <div class="cc-merchant">
                <h2>{{ group.merchantName || '商家' }}</h2>
                <span class="chip" :class="{ 'chip-plain': !isOpen }">
                  {{ Number(group.openStatus) === 1 ? '营业中' : (Number(group.openStatus) === 2 ? '已停业' : '待开业') }}
                </span>
              </div>

              <ul class="cc-items">
                <li v-for="item in group.items" :key="item.cartItemId || item.productId" class="cc-item">
                  <div class="cc-item-main">
                    <span class="cc-item-title">{{ item.productTitle }}</span>
                    <span class="cc-item-price">¥{{ money(item.price) }} × {{ item.quantity }}</span>
                    <span v-if="stockWarning(item)" class="cc-stock-warn">{{ stockWarning(item) }}</span>
                  </div>
                  <span class="cc-item-amount">¥{{ money(item.amount) }}</span>
                </li>
              </ul>
            </section>

            <section v-if="isOpen" class="panel cc-block">
              <div class="cc-block-head">
                <h3>优惠券</h3>
              </div>

              <div class="cc-group-head">
                <span class="cc-group-title">可用优惠券</span>
                <span class="cc-group-count">{{ couponsLoading ? '加载中…' : usableCount + ' 张' }}</span>
              </div>
              <div class="cc-coupons">
                <button type="button" class="cc-coupon" :class="{ on: !selectedCouponId }"
                        :disabled="quoting || submitting" @click="pickCoupon(null)">
                  <span class="cc-radio" :class="{ on: !selectedCouponId }"></span>
                  <span class="cc-coupon-plain">不使用优惠券</span>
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
                  <span class="cc-coupon-note">{{ v.reason || '至 ' + String(v.coupon.expireAt).slice(0, 10) }}</span>
                </button>

                <p v-if="!couponViews.length" class="cc-coupon-empty">本单暂无可用优惠券</p>

                <p v-if="couponReason" class="cc-coupon-reason">{{ couponReason }}</p>
              </div>

              <!-- 不可用优惠券单独成组：标题行是开关，券卡只在展开后出现在标题下方 -->
              <template v-if="unusableViews.length">
                <button type="button" class="cc-group-head cc-group-toggle"
                        :aria-expanded="showUnusable" aria-controls="cc-unusable"
                        @click="showUnusable = !showUnusable">
                  <span class="cc-group-title">不可用优惠券</span>
                  <span class="cc-group-count">
                    {{ unusableViews.length }} 张
                    <span class="cc-group-action">{{ showUnusable ? '收起' : '展开' }}</span>
                  </span>
                </button>

                <div v-if="showUnusable" id="cc-unusable" class="cc-coupons cc-coupons-unusable">
                  <button v-for="v in unusableViews" :key="v.coupon.id" type="button" class="cc-coupon off"
                          disabled>
                    <span class="cc-radio"></span>
                    <span class="cc-coupon-main">
                      <b>¥{{ Number(v.coupon.discountAmount).toFixed(0) }}</b>
                      <span class="cc-coupon-text">
                        <span class="cc-coupon-name">{{ couponName(v.coupon) }}</span>
                        <span class="cc-coupon-sub">
                          满 {{ Number(v.coupon.thresholdAmount).toFixed(0) }} 可用 · {{ couponScope(v.coupon) }}
                        </span>
                      </span>
                    </span>
                    <span class="cc-coupon-note">{{ v.reason }}</span>
                  </button>
                </div>
              </template>
            </section>
          </div>

          <aside class="cc-aside">
            <div class="panel cc-summary">
              <h3 class="cc-summary-title">金额明细</h3>

              <div class="cc-line"><span>原价</span><span>¥{{ money(originalAmount) }}</span></div>
              <div class="cc-line">
                <span>优惠</span>
                <span :class="{ 'is-discount': discountAmount }">
                  <template v-if="discountAmount > 0">−¥{{ money(discountAmount) }}</template>
                  <template v-else>¥0.00</template>
                </span>
              </div>

              <div class="cc-total">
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

              <button class="btn-primary cc-submit"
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

              <p class="cc-note">下单后 15 分钟内未支付会自动关闭。</p>
            </div>
          </aside>
        </div>
      </template>
    </PageState>

    <div v-if="!loading && !loadFailed && !group" class="cc-empty-action">
      <button class="btn-primary" @click="router.push('/cart')">返回购物车</button>
    </div>
  </div>
</template>

<style scoped>
/* ---------- 页头 ---------- */
.page-head {
  padding: 0 0 24px;
  border-bottom: 2px solid var(--ink);
  margin-bottom: 24px;
}
.cc-back {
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

.cc-error {
  padding: 32px;
  text-align: center;
}
.cc-error p {
  margin: 0 0 16px;
  color: var(--danger);
  font-size: 14px;
}

.cc-notice {
  margin-bottom: 16px;
  padding: 16px 20px;
  border: 2px solid var(--ink);
  border-left: 8px solid var(--danger);
  background: var(--ink-3);
  color: var(--ink);
  font-size: 14px;
  line-height: 1.8;
}

.cc-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 360px;
  gap: 24px;
  align-items: start;
}

/* ---------- 商家与菜品 ---------- */
.cc-merchant-panel { padding: 24px; }
.cc-tag-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.cc-count {
  margin-left: auto;
  color: var(--ink-mute);
  font-size: 13px;
  font-variant-numeric: tabular-nums;
}
.cc-merchant {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 12px;
}
.cc-merchant h2 {
  margin: 0;
  font-size: 28px;
  line-height: 1.3;
  letter-spacing: .01em;
}

.cc-items {
  list-style: none;
  margin: 20px 0 0;
  padding: 0;
  border-top: 2px solid var(--ink);
}
.cc-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 0;
  border-bottom: 1px solid var(--line);
}
.cc-item:last-child { border-bottom: none; padding-bottom: 0; }
.cc-item-main {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
}
.cc-item-title {
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 700;
  line-height: 1.5;
}
.cc-item-price {
  font-size: 12px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.cc-stock-warn {
  display: inline-flex;
  padding: 2px 8px;
  border: 1.5px solid var(--danger);
  color: var(--danger);
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
}
.cc-item-amount {
  flex: 0 0 auto;
  min-width: 88px;
  text-align: right;
  font-size: 17px;
  font-weight: 800;
  letter-spacing: -.01em;
  font-variant-numeric: tabular-nums;
}

/* ---------- 分块 ---------- */
.cc-block {
  padding: 20px 24px;
  margin-top: 16px;
}
.cc-block-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.cc-block-head h3 {
  margin: 0;
  font-size: 18px;
  letter-spacing: .02em;
}

/* ---------- 优惠券 ---------- */
.cc-coupons {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.cc-coupon {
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
.cc-coupon:hover:not(:disabled) {
  border-color: var(--ink);
  background: var(--ink-3);
}
.cc-coupon.on {
  border-color: var(--ink);
  background: var(--lime-soft);
  box-shadow: inset 4px 0 0 var(--ink);
}
.cc-coupon.off { opacity: .45; cursor: not-allowed; }
.cc-coupon:disabled { cursor: not-allowed; }

.cc-radio {
  width: 16px;
  height: 16px;
  flex: 0 0 16px;
  position: relative;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.cc-radio.on { background: var(--ink); }
.cc-radio.on::after {
  content: "";
  position: absolute;
  left: 3px;
  top: 3px;
  width: 6px;
  height: 6px;
  background: var(--lime);
}

.cc-coupon-plain { font-weight: 600; }
.cc-coupon-main {
  display: flex;
  align-items: center;
  gap: 12px;
  flex: 1 1 auto;
  min-width: 0;
}
.cc-coupon-main b {
  flex: 0 0 auto;
  font-size: 20px;
  font-weight: 800;
  font-variant-numeric: tabular-nums;
}
.cc-coupon-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.cc-coupon-name {
  font-size: 14px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.cc-coupon-sub {
  font-size: 12px;
  color: var(--ink-mute);
}
.cc-coupon-note {
  flex: 0 0 auto;
  max-width: 40%;
  font-size: 12px;
  color: var(--ink-mute);
  text-align: right;
  line-height: 1.5;
}
.cc-coupon-reason {
  margin: 4px 0 0;
  color: var(--danger);
  font-size: 13px;
  line-height: 1.7;
}
.cc-coupon-empty {
  margin: 4px 0 0;
  padding: 10px 16px;
  color: var(--ink-mute);
  font-size: 13px;
  line-height: 1.7;
}
/* 优惠券按「可用 / 不可用」两组展示：不可用组标题行就是展开开关 */
.cc-group-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  width: 100%;
  margin: 0 0 10px;
  padding: 0 0 8px;
  border-bottom: 1px solid var(--line-2);
}
.cc-group-toggle {
  margin-top: 18px;
  border: 0;
  border-radius: 0;
  background: transparent;
  color: var(--ink);
  font-family: var(--font-sans);
  text-align: left;
  cursor: pointer;
}
.cc-group-toggle:hover .cc-group-title { box-shadow: inset 0 -2px 0 var(--lime); }
.cc-group-toggle:focus-visible { outline: 2px solid var(--ink); outline-offset: 3px; }
.cc-group-title { font-size: 14px; font-weight: 700; letter-spacing: .02em; }
.cc-group-count {
  color: var(--ink-mute);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.cc-group-action { margin-left: 10px; color: var(--ink); font-weight: 600; }

/* ---------- 金额 ---------- */
.cc-summary {
  position: sticky;
  top: 88px;
  padding: 24px;
}
.cc-summary-title {
  margin: 0 0 16px;
  font-size: 20px;
  letter-spacing: .02em;
}
.cc-line {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding: 8px 0;
  border-bottom: 1px solid var(--line);
  font-size: 14px;
  color: var(--ink-soft);
}
.cc-line > span:last-child {
  text-align: right;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.cc-line .is-discount { color: var(--ok); }
.cc-total {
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
.cc-total b {
  padding: 2px 8px;
  background: var(--lime);
  font-size: 32px;
  line-height: 1.1;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
}
.cc-quote-state {
  margin: 16px 0 0;
  color: var(--ink-mute);
  font-size: 13px;
  line-height: 1.7;
}
.cc-quote-state.is-error { color: var(--danger); }
.cc-retry {
  padding: 0 2px;
  color: var(--ink);
  font-size: 13px;
  font-weight: 700;
  text-decoration: underline;
  text-decoration-color: var(--lime);
  text-decoration-thickness: 2px;
  text-underline-offset: 3px;
}
.cc-submit {
  width: 100%;
  margin-top: 24px;
  padding: 13px 22px;
  font-size: 16px;
}
.cc-note {
  margin: 16px 0 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--ink-mute);
}

.cc-empty-action {
  margin-top: 16px;
  text-align: center;
}

@media (max-width: 900px) {
  .cc-grid { grid-template-columns: 1fr; }
  .cc-summary { position: static; }
}
@media (max-width: 640px) {
  .page-head { align-items: flex-start; }
  .cc-merchant-panel { padding: 20px; }
  .cc-merchant h2 { font-size: 24px; }
  .cc-block { padding: 16px 20px; }
  .cc-summary { padding: 20px; }
  .cc-coupon {
    flex-wrap: wrap;
    row-gap: 8px;
  }
  .cc-coupon-note {
    max-width: none;
    width: 100%;
    text-align: left;
    padding-left: 28px;
  }
  .cc-total b { font-size: 28px; }
}
</style>
