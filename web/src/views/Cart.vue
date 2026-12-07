<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { cartApi } from '../api'
import { cart } from '../store/cart'
import PageState from '../components/PageState.vue'

const router = useRouter()

const loading = ref(true)
const failed = ref(false)
const groups = ref([])
const totalQuantity = ref(0)
// 按 productId 记在途请求：同一行按钮在请求完成前不能重复点，避免数量被并发改乱
const pendingItems = ref({})
const clearingGroups = ref({})

const OPEN_STATUS = { 0: '待开业', 1: '营业中', 2: '已停业' }

const totalAmount = computed(() =>
  groups.value.reduce((sum, g) => sum + Number(g.totalAmount || 0), 0)
)

const isEmpty = computed(() => !loading.value && !failed.value && !groups.value.length)

const money = (v) => Number(v || 0).toFixed(2)
const openText = (g) => OPEN_STATUS[g.openStatus] || '状态未知'
const isOpen = (g) => Number(g.openStatus) === 1
const isPending = (item) => !!pendingItems.value[item.productId]
const canIncrease = (item) => {
  const stock = Number(item.stock)
  // 库存字段缺失时不锁死按钮，交给加购接口兜底
  if (!Number.isFinite(stock)) return true
  return Number(item.quantity) < stock
}
const groupBusy = (g) => !!clearingGroups.value[g.merchantId]
  || (g.items || []).some((item) => !!pendingItems.value[item.productId])
const groupQuantity = (g) => {
  const total = Number(g.totalQuantity)
  if (Number.isFinite(total)) return total
  return (g.items || []).reduce((sum, i) => sum + (Number(i.quantity) || 0), 0)
}
const itemAmount = (item) => {
  const amount = Number(item.amount)
  return Number.isFinite(amount) ? amount : Number(item.price || 0) * Number(item.quantity || 0)
}

/** 超过库存只提示，不把这一行藏掉：用户需要看见它才能决定删还是减 */
function stockWarning(item) {
  const stock = Number(item.stock)
  const quantity = Number(item.quantity)
  if (!Number.isFinite(stock) || quantity <= stock) return ''
  return stock > 0 ? `库存仅剩 ${stock} 件` : '已售罄，请移除'
}

async function fetchCart() {
  const data = await cartApi.list()
  groups.value = Array.isArray(data?.groups) ? data.groups : []
  totalQuantity.value = Number(data?.totalQuantity) || groups.value.reduce(
    (sum, g) => sum + groupQuantity(g),
    0
  )
}

async function load() {
  loading.value = true
  failed.value = false
  try {
    await fetchCart()
    cart.refresh()
  } catch {
    // request 已提示；这里再给页面一个可重试的错误态，不能静默留白
    groups.value = []
    totalQuantity.value = 0
    failed.value = true
  } finally {
    loading.value = false
  }
}

/** 增删改成功后静默重取：小计/总件数以服务端为准，失败也保留当前列表 */
async function refreshAfterMutation() {
  try {
    await fetchCart()
  } catch {
    // 请求层已提示，保留旧数据，避免整页闪成错误态
  }
  cart.refresh()
}

function markPending(productId, busy) {
  const next = { ...pendingItems.value }
  if (busy) next[productId] = true
  else delete next[productId]
  pendingItems.value = next
}

async function updateQuantity(item, nextQuantity) {
  if (isPending(item)) return
  if (Number(nextQuantity) > Number(item.stock)) {
    ElMessage.warning('已超过库存')
    return
  }
  markPending(item.productId, true)
  try {
    await cartApi.update(item.productId, Number(nextQuantity))
    await refreshAfterMutation()
  } catch {
    // 库存变化/单品不存在等已由 request 提示
  } finally {
    markPending(item.productId, false)
  }
}

function changeQuantity(item, delta) {
  if (isPending(item)) return
  const next = Number(item.quantity) + delta
  // 数量减到 0 等同删除；单独调用删除接口，不依赖后端对 quantity=0 的处理
  if (next <= 0) {
    removeItem(item)
    return
  }
  updateQuantity(item, next)
}

async function removeItem(item) {
  if (isPending(item)) return
  markPending(item.productId, true)
  try {
    await cartApi.remove(item.productId)
    ElMessage.success('已移出购物车')
    await refreshAfterMutation()
  } catch {
    // 已提示
  } finally {
    markPending(item.productId, false)
  }
}

async function clearGroup(group) {
  if (groupBusy(group)) return
  try {
    await ElMessageBox.confirm(
      `确定清空「${group.merchantName || '该商家'}」购物车里的全部菜品吗？`,
      '清空购物车',
      { confirmButtonText: '确定清空', cancelButtonText: '再想想', type: 'warning' }
    )
  } catch {
    return
  }

  clearingGroups.value = { ...clearingGroups.value, [group.merchantId]: true }
  try {
    await cartApi.clear(group.merchantId)
    ElMessage.success('已清空该商家购物车')
    await refreshAfterMutation()
  } catch {
    // 已提示
  } finally {
    const next = { ...clearingGroups.value }
    delete next[group.merchantId]
    clearingGroups.value = next
  }
}

function checkout(group) {
  if (!isOpen(group)) {
    ElMessage.warning('商家当前休息中，暂不可下单')
    return
  }
  router.push('/checkout/cart/' + group.merchantId)
}

onMounted(load)
</script>

<template>
  <div class="page cart-page">
    <header class="page-head">
      <div class="page-title-row">
        <h1>我的<span class="accent-text">购物车</span></h1>
        <span class="eyebrow">共 {{ totalQuantity }} 件</span>
      </div>
      <p class="page-sub">按商家分组，同一家一起结算；小计与总件数以服务端为准。</p>
    </header>

    <div class="cart-toolbar">
      <p class="cart-toolbar-note">商家休息时仍可保留菜品，营业后再结算。</p>
      <button type="button" class="btn-ghost btn-sm" :disabled="loading" @click="load">刷新</button>
    </div>

    <div v-if="failed && !loading" class="cart-error panel">
      <p>购物车加载失败，请检查网络后重试</p>
      <button class="btn-ghost btn-sm" @click="load">重新加载</button>
    </div>

    <PageState v-else :loading="loading" :empty="isEmpty" empty-text="购物车还是空的">
      <div class="cart-groups">
        <section v-for="g in groups" :key="g.merchantId" class="panel cart-group">
          <div class="cart-group-head">
            <div class="cart-group-title">
              <h2>{{ g.merchantName || '未知商家' }}</h2>
              <span class="chip" :class="{ 'chip-plain': !isOpen(g) }">{{ openText(g) }}</span>
            </div>
            <div class="cart-group-actions">
              <span class="cart-group-count">{{ groupQuantity(g) }} 件</span>
              <button type="button" class="btn-text danger"
                      :disabled="groupBusy(g)"
                      @click="clearGroup(g)">
                {{ clearingGroups[g.merchantId] ? '清空中…' : '清空' }}
              </button>
            </div>
          </div>

          <p v-if="!isOpen(g)" class="cart-group-hint">商家休息中，暂时无法下单</p>

          <ul class="cart-items">
            <li v-for="item in g.items" :key="item.cartItemId || item.productId" class="cart-item">
              <div class="cart-item-main">
                <div class="cart-item-title-row">
                  <h3 class="cart-item-title">{{ item.productTitle }}</h3>
                  <span v-if="stockWarning(item)" class="cart-stock-warn">{{ stockWarning(item) }}</span>
                </div>
                <p class="cart-item-price">单价 ¥{{ money(item.price) }}</p>
              </div>

              <div class="cart-stepper">
                <button type="button" aria-label="减少数量"
                        :disabled="isPending(item) || !!clearingGroups[g.merchantId]"
                        @click="changeQuantity(item, -1)">−</button>
                <span>{{ item.quantity }}</span>
                <button type="button" aria-label="增加数量"
                        :disabled="isPending(item) || !!clearingGroups[g.merchantId] || !canIncrease(item)"
                        @click="changeQuantity(item, 1)">＋</button>
              </div>

              <div class="cart-item-amount">¥{{ money(itemAmount(item)) }}</div>

              <button type="button" class="btn-text danger cart-item-remove"
                      :disabled="isPending(item) || !!clearingGroups[g.merchantId]"
                      @click="removeItem(item)">
                删除
              </button>
            </li>
          </ul>

          <div class="cart-group-foot">
            <p class="cart-group-subtotal">
              <span>本店小计</span>
              <b>¥{{ money(g.totalAmount) }}</b>
            </p>
            <button type="button" class="btn-primary" :disabled="!isOpen(g) || groupBusy(g)" @click="checkout(g)">
              {{ isOpen(g) ? '去结算' : '商家休息中' }}
            </button>
          </div>
        </section>
      </div>
    </PageState>

    <div v-if="isEmpty" class="cart-empty-action">
      <router-link class="btn-primary" to="/merchants">去逛商家</router-link>
    </div>

    <div v-if="!loading && !failed && groups.length" class="cart-summary">
      <div class="cart-summary-info">
        <span class="cart-summary-count">共 {{ totalQuantity }} 件</span>
        <span class="cart-summary-total">合计 <b>¥{{ money(totalAmount) }}</b></span>
      </div>
      <router-link class="btn-ghost btn-sm" to="/merchants">继续逛逛</router-link>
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
.page-title-row {
  display: flex;
  align-items: flex-end;
  gap: 16px;
  flex-wrap: wrap;
}
.page-head h1 {
  margin: 0;
  font-size: clamp(32px, 4vw, 46px);
  line-height: 1.12;
  letter-spacing: -.01em;
}
.page-sub {
  margin: 12px 0 0;
  max-width: 640px;
  color: var(--ink-mute);
  font-size: 15px;
  line-height: 1.8;
}

.cart-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}
.cart-toolbar-note {
  margin: 0;
  font-size: 13px;
  color: var(--ink-mute);
}

.cart-error {
  padding: 32px;
  text-align: center;
}
.cart-error p {
  margin: 0 0 16px;
  color: var(--danger);
  font-size: 14px;
}

.cart-groups {
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.cart-group { overflow: hidden; }

.cart-group-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 20px 24px;
  border-bottom: 2px solid var(--ink);
  flex-wrap: wrap;
}
.cart-group-title {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  min-width: 0;
}
.cart-group-title h2 {
  margin: 0;
  font-size: 24px;
  line-height: 1.3;
}
.cart-group-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-left: auto;
}
.cart-group-count {
  font-size: 13px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.cart-group-hint {
  margin: 0;
  padding: 12px 24px;
  border-bottom: 1px solid var(--line);
  color: var(--danger);
  font-size: 13px;
}

.cart-items {
  list-style: none;
  margin: 0;
  padding: 0 24px;
}
.cart-item {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 16px 0;
  border-bottom: 1px solid var(--line);
}
.cart-item:last-child { border-bottom: none; }
.cart-item-main { flex: 1 1 auto; min-width: 0; }
.cart-item-title-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}
.cart-item-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 18px;
  font-weight: 700;
  line-height: 1.4;
}
.cart-item-price {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.cart-stock-warn {
  display: inline-flex;
  padding: 2px 8px;
  border: 1.5px solid var(--danger);
  color: var(--danger);
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
}

.cart-stepper {
  display: inline-flex;
  align-items: center;
  flex: 0 0 auto;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.cart-stepper button {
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
.cart-stepper button:hover:not(:disabled) { background: var(--lime); }
.cart-stepper button[disabled] { opacity: .3; cursor: not-allowed; }
.cart-stepper span {
  min-width: 40px;
  border-left: 2px solid var(--ink);
  border-right: 2px solid var(--ink);
  line-height: 28px;
  text-align: center;
  font-size: 14px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

.cart-item-amount {
  flex: 0 0 auto;
  min-width: 96px;
  text-align: right;
  font-size: 18px;
  font-weight: 800;
  letter-spacing: -.01em;
  font-variant-numeric: tabular-nums;
}
.cart-item-remove { flex: 0 0 auto; }
.cart-item-remove[disabled] { opacity: .35; cursor: not-allowed; }

.cart-group-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 24px;
  border-top: 2px solid var(--ink);
  background: var(--ink-3);
  flex-wrap: wrap;
}
.cart-group-subtotal {
  margin: 0;
  display: flex;
  align-items: baseline;
  gap: 12px;
}
.cart-group-subtotal span {
  font-size: 13px;
  color: var(--ink-mute);
}
.cart-group-subtotal b {
  font-size: 28px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
}

.cart-empty-action {
  margin-top: 16px;
  text-align: center;
}

.cart-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-top: 24px;
  padding: 20px 24px;
  background: var(--ink);
  border: 2px solid var(--ink);
  color: #fff;
}
.cart-summary-info {
  display: flex;
  align-items: baseline;
  gap: 16px;
  flex-wrap: wrap;
}
.cart-summary-count {
  font-size: 13px;
  color: rgba(255, 255, 255, .66);
  font-variant-numeric: tabular-nums;
}
.cart-summary-total {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 14px;
  color: rgba(255, 255, 255, .74);
}
.cart-summary-total b {
  font-size: 30px;
  font-weight: 800;
  line-height: 1;
  color: var(--lime);
  font-variant-numeric: tabular-nums;
}
.cart-summary .btn-ghost {
  border-color: rgba(255, 255, 255, .7);
  color: #fff;
}
.cart-summary .btn-ghost:hover {
  border-color: var(--lime);
  background: var(--lime);
  color: var(--ink);
}

@media (max-width: 720px) {
  .cart-group-head { padding: 16px; }
  .cart-items { padding: 0 16px; }
  .cart-item {
    flex-wrap: wrap;
    gap: 12px;
  }
  .cart-item-main { flex: 1 1 100%; }
  .cart-item-amount {
    margin-left: auto;
    min-width: 0;
  }
  .cart-item-remove { padding: 4px 8px; }
  .cart-group-actions { margin-left: auto; }
  .cart-group-foot { padding: 16px; }
  .cart-group-foot .btn-primary { width: 100%; }
  .cart-group-title h2 { font-size: 20px; }
  .cart-summary { align-items: flex-start; padding: 16px; }
  .cart-summary .btn-ghost { margin-left: auto; }
  .cart-toolbar { justify-content: flex-end; }
  .cart-toolbar-note { display: none; }
}
</style>
