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
  <div class="page">
    <section style="padding:40px 0 26px">
      <p class="eyebrow">Cart</p>
      <h1 class="hero-title" style="font-size:clamp(30px,4vw,46px);margin-top:14px">
        我的<span class="gold-text">购物车</span>
      </h1>
      <p class="hero-sub">按商家分组，凑单更划算。</p>
    </section>

    <div class="cart-toolbar">
      <span class="dim">共 {{ totalQuantity }} 件</span>
      <button class="btn-ghost btn-sm" :disabled="loading" @click="load">刷新</button>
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
              <span v-if="!isOpen(g)" class="cart-group-hint">商家休息中，暂时无法下单</span>
            </div>
            <div class="cart-group-actions">
              <span class="dim">共 {{ groupQuantity(g) }} 件</span>
              <button class="btn-text danger"
                      :disabled="groupBusy(g)"
                      @click="clearGroup(g)">
                {{ clearingGroups[g.merchantId] ? '清空中…' : '清空' }}
              </button>
            </div>
          </div>

          <ul class="cart-items">
            <li v-for="item in g.items" :key="item.cartItemId || item.productId" class="cart-item">
              <div class="cart-item-main">
                <div class="cart-item-title-row">
                  <h3 class="cart-item-title">{{ item.productTitle }}</h3>
                  <span v-if="stockWarning(item)" class="cart-stock-warn">{{ stockWarning(item) }}</span>
                </div>
                <div class="cart-item-price">单价 ¥{{ money(item.price) }}</div>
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

              <button class="btn-text danger cart-item-remove"
                      :disabled="isPending(item) || !!clearingGroups[g.merchantId]"
                      @click="removeItem(item)">
                删除
              </button>
            </li>
          </ul>

          <div class="cart-group-foot">
            <div class="cart-group-subtotal">
              <span class="dim">本店小计</span>
              <span class="cart-group-total">¥{{ money(g.totalAmount) }}</span>
            </div>
            <button class="btn-gold" :disabled="!isOpen(g) || groupBusy(g)" @click="checkout(g)">
              {{ isOpen(g) ? '去结算' : '商家休息中' }}
            </button>
          </div>
        </section>
      </div>
    </PageState>

    <div v-if="isEmpty" class="cart-empty-action">
      <router-link class="btn-gold" to="/merchants">去逛商家</router-link>
    </div>

    <div v-if="!loading && !failed && groups.length" class="panel cart-summary">
      <div class="cart-summary-info">
        <span class="dim">共 {{ totalQuantity }} 件</span>
        <span class="cart-summary-total">合计 <b>¥{{ money(totalAmount) }}</b></span>
      </div>
      <router-link class="btn-ghost btn-sm" to="/merchants">继续逛逛</router-link>
    </div>
  </div>
</template>

<style scoped>
.cart-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 18px;
}

.cart-error {
  padding: 28px;
  text-align: center;
}
.cart-error p {
  margin: 0 0 16px;
  color: var(--danger);
  font-size: 13px;
  letter-spacing: .04em;
}

.cart-groups {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.cart-group { padding: 22px 24px; }

.cart-group-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--line);
  flex-wrap: wrap;
}
.cart-group-title {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  min-width: 0;
}
.cart-group-title h2 {
  margin: 0;
  font-size: 19px;
  letter-spacing: .03em;
}
.cart-group-hint {
  font-size: 11.5px;
  color: var(--text-3);
  letter-spacing: .04em;
}
.cart-group-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

.cart-items {
  list-style: none;
  margin: 0;
  padding: 0;
}

.cart-item {
  display: flex;
  align-items: center;
  gap: 18px;
  padding: 16px 0;
  border-bottom: 1px solid rgba(255, 255, 255, .05);
}
.cart-item:last-child { border-bottom: none; }
.cart-item-main { flex: 1; min-width: 0; }
.cart-item-title-row {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}
.cart-item-title {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 15px;
  letter-spacing: .03em;
  line-height: 1.5;
}
.cart-stock-warn {
  padding: 1px 8px;
  border-radius: 999px;
  border: 1px solid rgba(217, 83, 79, .32);
  background: rgba(217, 83, 79, .08);
  color: var(--danger);
  font-size: 10.5px;
  letter-spacing: .04em;
}
.cart-item-price {
  margin-top: 5px;
  font-size: 12px;
  color: var(--text-3);
  letter-spacing: .04em;
}

.cart-stepper {
  display: inline-flex;
  align-items: center;
  border: 1px solid var(--line-2);
  border-radius: 999px;
  overflow: hidden;
  flex: 0 0 auto;
}
.cart-stepper button {
  width: 34px;
  height: 32px;
  border: none;
  background: transparent;
  color: var(--gold-4);
  font-size: 14px;
  cursor: pointer;
  transition: background .2s ease;
}
.cart-stepper button:hover:not(:disabled) { background: rgba(201, 162, 39, .1); }
.cart-stepper button[disabled] { opacity: .3; cursor: not-allowed; }
.cart-stepper span {
  min-width: 40px;
  text-align: center;
  font-size: 13.5px;
}

.cart-item-amount {
  flex: 0 0 auto;
  min-width: 90px;
  text-align: right;
  font-family: var(--font-serif);
  font-size: 18px;
  color: var(--gold-4);
}
.cart-item-remove { flex: 0 0 auto; }
.cart-item-remove[disabled] { opacity: .35; cursor: not-allowed; }

.cart-group-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding-top: 16px;
  border-top: 1px solid var(--line);
  flex-wrap: wrap;
}
.cart-group-subtotal {
  display: flex;
  align-items: baseline;
  gap: 10px;
}
.cart-group-total {
  font-family: var(--font-serif);
  font-size: 24px;
  color: var(--gold-4);
}

.cart-empty-action {
  margin-top: -22px;
  padding-bottom: 20px;
  text-align: center;
}

.cart-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-top: 20px;
  padding: 18px 24px;
  flex-wrap: wrap;
}
.cart-summary-info {
  display: flex;
  align-items: baseline;
  gap: 18px;
  flex-wrap: wrap;
}
.cart-summary-total { font-size: 13px; color: var(--text-2); }
.cart-summary-total b {
  margin-left: 6px;
  font-family: var(--font-serif);
  font-size: 26px;
  color: var(--gold-4);
}

@media (max-width: 720px) {
  .cart-group { padding: 18px 16px; }
  .cart-item {
    flex-wrap: wrap;
    gap: 10px 14px;
  }
  .cart-item-main { flex: 1 1 100%; }
  .cart-item-amount {
    margin-left: auto;
    min-width: 0;
  }
  .cart-item-remove { padding: 4px 6px; }
  .cart-group-actions { margin-left: 0; }
  .cart-summary { align-items: flex-start; }
}
</style>
