<script setup>
import { ref, onMounted } from 'vue'

const token = ref(localStorage.getItem('token') || '')
const phone = ref('13800000009')
const password = ref('123456')
const nickname = ref('')
const err = ref('')
const loading = ref(false)

const merchants = ref([])
const products = ref([])
const coupons = ref([])
const orders = ref([])
const tab = ref('merchants')

async function api(path, options = {}) {
  const headers = { 'Content-Type': 'application/json', ...(options.headers || {}) }
  if (token.value) headers.Authorization = 'Bearer ' + token.value
  const res = await fetch('/api' + path, { ...options, headers })
  const body = await res.json()
  if (body.code !== 0) throw new Error(body.message || 'request failed')
  return body.data
}

function handle(e) {
  err.value = e.message || String(e)
}

async function login() {
  err.value = ''
  loading.value = true
  try {
    const data = await api('/auth/login', {
      method: 'POST',
      body: JSON.stringify({ phone: phone.value, password: password.value })
    })
    token.value = data.token
    localStorage.setItem('token', data.token)
    await loadAll()
  } catch (e) { handle(e) } finally { loading.value = false }
}

async function register() {
  err.value = ''
  try {
    const data = await api('/auth/register', {
      method: 'POST',
      body: JSON.stringify({ phone: phone.value, password: password.value, nickname: nickname.value })
    })
    token.value = data.token
    localStorage.setItem('token', data.token)
    await loadAll()
  } catch (e) { handle(e) }
}

function logout() {
  token.value = ''
  localStorage.removeItem('token')
  merchants.value = []; products.value = []; coupons.value = []; orders.value = []
}

async function loadMerchants() { merchants.value = await api('/merchants') }
async function loadProducts() { products.value = await api('/products') }
async function loadCoupons() { coupons.value = await api('/coupons/mine') }
async function loadOrders() { orders.value = await api('/orders/mine') }

async function loadAll() {
  try {
    await Promise.all([loadMerchants(), loadProducts(), loadCoupons(), loadOrders()])
  } catch (e) { handle(e) }
}

async function loadTemplates() { return api('/coupons/templates') }
const templates = ref([])

async function refreshTemplates() {
  try { templates.value = await loadTemplates() } catch (e) { handle(e) }
}

async function receive(id) {
  err.value = ''
  try {
    await api('/coupons/' + id + '/receive', { method: 'POST' })
    await Promise.all([loadCoupons(), refreshTemplates()])
  } catch (e) { handle(e) }
}

const statusText = { 10: '待支付', 20: '已支付', 30: '已取消', 40: '已超时', 50: '异常' }
const statusOf = (s) => statusText[s] || s

onMounted(async () => {
  if (token.value) await loadAll()
  await refreshTemplates()
})
</script>

<template>
  <div class="wrap">
    <div class="card">
      <h2>本地生活 · M0</h2>
      <div v-if="!token" class="row">
        <input v-model="phone" placeholder="手机号" />
        <input v-model="password" type="password" placeholder="密码" />
        <input v-model="nickname" placeholder="昵称(注册用)" />
        <button @click="login" :disabled="loading">登录</button>
        <button class="ghost" @click="register">注册</button>
      </div>
      <div v-else class="row">
        <span class="tag">已登录</span>
        <button class="ghost" @click="logout">退出</button>
      </div>
      <div v-if="err" class="err">{{ err }}</div>
    </div>

    <div class="card">
      <div class="row" style="margin-bottom: 12px">
        <button :class="{ ghost: tab !== 'merchants' }" @click="tab = 'merchants'">商家</button>
        <button :class="{ ghost: tab !== 'products' }" @click="tab = 'products'">套餐</button>
        <button :class="{ ghost: tab !== 'coupons' }" @click="tab = 'coupons'">优惠券</button>
        <button :class="{ ghost: tab !== 'orders' }" @click="tab = 'orders'">我的订单</button>
      </div>

      <div v-if="tab === 'merchants'">
        <div v-for="m in merchants" :key="m.id" class="item">
          <div>
            <h3>{{ m.name }}</h3>
            <div class="muted">{{ m.category }} · {{ m.address }} · 评分 {{ m.rating }}</div>
          </div>
          <span class="tag">均价 {{ m.avgPrice }}</span>
        </div>
        <div v-if="!merchants.length" class="muted">暂无数据</div>
      </div>

      <div v-if="tab === 'products'">
        <div v-for="p in products" :key="p.id" class="item">
          <div>
            <h3>{{ p.title }}</h3>
            <div class="muted">{{ p.description }} · 库存 {{ p.stock }}</div>
          </div>
          <span class="price">¥{{ p.salePrice }}</span>
        </div>
        <div v-if="!products.length" class="muted">暂无数据</div>
      </div>

      <div v-if="tab === 'coupons'">
        <h2>可领</h2>
        <div v-for="t in templates" :key="t.id" class="item">
          <div>
            <h3>{{ t.title }}</h3>
            <div class="muted">满 {{ t.thresholdAmount }} 减 {{ t.discountAmount }} · 剩余 {{ t.totalCount - t.issuedCount }}</div>
          </div>
          <button @click="receive(t.id)">领取</button>
        </div>
        <h2 style="margin-top: 16px">我的券</h2>
        <div v-for="c in coupons" :key="c.id" class="item">
          <div>
            <h3>满 {{ c.thresholdAmount }} 减 {{ c.discountAmount }}</h3>
            <div class="muted">状态 {{ c.status }}</div>
          </div>
        </div>
        <div v-if="!coupons.length" class="muted">还没领过</div>
      </div>

      <div v-if="tab === 'orders'">
        <div v-for="o in orders" :key="o.id" class="item">
          <div>
            <h3>{{ o.productTitle }}</h3>
            <div class="muted">{{ o.orderNo }} · {{ statusOf(o.status) }}</div>
          </div>
          <span class="price">¥{{ o.payAmount }}</span>
        </div>
        <div v-if="!orders.length" class="muted">暂无订单</div>
      </div>
    </div>
  </div>
</template>