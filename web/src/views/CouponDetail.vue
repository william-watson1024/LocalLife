<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { auth } from '../store/auth'
import PageState from '../components/PageState.vue'

const route = useRoute()
const router = useRouter()
const detail = ref(null)
const loading = ref(true)
const error = ref(null)
const claim = ref(null)
const claiming = ref(false)
const notice = ref('')
const received = ref(false)
const unavailable = ref(false)
const now = ref(Date.now())
const storageKey = auth.user?.userId == null ? null : 'll_seckill_claims:' + auth.user.userId
let clock
let loadVersion = 0
let claimVersion = 0
let disposed = false

const state = computed(() => {
  if (!detail.value) return null
  if (detail.value.state === 'OFF_SHELF') return 'OFF_SHELF'
  if (now.value < Date.parse(detail.value.startAt)) return 'NOT_STARTED'
  if (now.value >= Date.parse(detail.value.endAt)) return 'ENDED'
  return 'OPEN'
})

const remaining = computed(() => {
  if (state.value !== 'NOT_STARTED' && state.value !== 'OPEN') return ''
  const field = state.value === 'NOT_STARTED' ? 'startAt' : 'endAt'
  if (!detail.value[field]) return ''
  const seconds = Math.max(0, Math.ceil((Date.parse(detail.value[field]) - now.value) / 1000))
  const days = Math.floor(seconds / 86400)
  const rest = seconds % 86400
  const clock = [Math.floor(rest / 3600), Math.floor(rest / 60) % 60, rest % 60]
    .map(part => String(part).padStart(2, '0')).join(':')
  // 活动普遍按天算，超过一天就先写天数，别显示成 582:46:47
  return days > 0 ? `${days} 天 ${clock}` : clock
})

const action = computed(() => {
  if (claiming.value) return '正在确认…'
  if (claim.value?.claimId) return '查询发放结果'
  if (claim.value?.requestId) return '重试抢券'
  if (state.value === 'NOT_STARTED') return '未开始'
  if (state.value === 'ENDED') return '已结束'
  if (state.value !== 'OPEN' || unavailable.value) return ''
  return received.value ? '再抢一张' : '立即抢券'
})

const canClaim = computed(() => !claiming.value && (
  claim.value?.requestId || (state.value === 'OPEN' && !unavailable.value)
))

function readClaims() {
  try {
    const saved = storageKey && JSON.parse(sessionStorage.getItem(storageKey) || '{}')
    return saved && typeof saved === 'object' && !Array.isArray(saved) ? saved : {}
  } catch {
    return {}
  }
}

function saveClaim(id, value) {
  claim.value = value
  if (!storageKey) return
  try {
    const saved = readClaims()
    if (value) saved[id] = value
    else delete saved[id]
    if (Object.keys(saved).length) sessionStorage.setItem(storageKey, JSON.stringify(saved))
    else sessionStorage.removeItem(storageKey)
  } catch { /* 当前页仍可继续确认请求 */ }
}

function createRequestId() {
  if (globalThis.crypto?.randomUUID) return globalThis.crypto.randomUUID()
  const bytes = globalThis.crypto.getRandomValues(new Uint8Array(16))
  return Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
}

async function load() {
  const id = String(route.params.id)
  const version = ++loadVersion
  loading.value = true
  error.value = null
  detail.value = null
  try {
    const data = await api.couponDetail(id)
    if (version === loadVersion) detail.value = data
  } catch (e) {
    if (version !== loadVersion) return
    if (e.unauthorized) {
      router.replace({ path: '/login', query: { redirect: route.fullPath } })
    } else {
      error.value = [400, 404].includes(e.code) ? 'missing' : 'retry'
    }
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

function showResult(id, result) {
  if (result.status === 'SUCCESS') {
    saveClaim(id, null)
    received.value = true
    unavailable.value = detail.value?.perUserLimit === 1 ||
      (result.claimCount != null && result.claimCount >= detail.value?.perUserLimit)
    notice.value = '已抢到，可在「我的券」查看'
    return true
  }
  if (result.status === 'FAILED') {
    saveClaim(id, null)
    unavailable.value = ['SOLD_OUT', 'LIMIT_REACHED', 'OFF_SHELF', 'ENDED'].includes(result.reason)
    notice.value = {
      SOLD_OUT: '该券已抢完',
      ENDED: '活动已结束',
      OFF_SHELF: '活动已下架',
      LIMIT_REACHED: '已达到领取上限',
      TIMEOUT: '发放超时，请稍后到「我的券」查看',
      SEND_FAILED: '抢购失败，请稍后重试'
    }[result.reason] || '领取失败，请稍后重试'
    return true
  }
  return false
}

async function poll(id, claimId, current) {
  for (let attempt = 0; attempt < 20; attempt++) {
    await new Promise(resolve => setTimeout(resolve, 500))
    if (!current()) return
    let result
    try {
      result = await api.seckillClaim(claimId)
    } catch {
      continue
    }
    if (!current() || showResult(id, result)) return
    if (result.status === 'UNKNOWN' && attempt >= 6) break
  }
  if (current()) notice.value = '已受理，正在发放，可稍后查询'
}

async function seckill() {
  if (!canClaim.value) return
  const id = String(route.params.id)
  const version = ++claimVersion
  const current = () => !disposed && version === claimVersion
  const tracked = claim.value
  claiming.value = true
  notice.value = ''
  try {
    if (tracked?.claimId) {
      notice.value = '已受理，正在发放'
      await poll(id, tracked.claimId, current)
      return
    }
    const requestId = tracked?.requestId || createRequestId()
    saveClaim(id, { requestId, claimId: null, status: 'UNKNOWN' })
    let result
    try {
      result = await api.seckillCoupon(id, requestId)
    } catch (e) {
      if (!current()) return
      if ([400, 401, 403, 404, 1000].includes(e.code) || (e.code === 429 && !tracked)) {
        saveClaim(id, null)
        notice.value = e.message
        unavailable.value = e.code === 1000 && /抢完|领取上限|最多领取|领取过|下架|已结束/.test(e.message)
      } else {
        notice.value = '暂未确认结果，请重试原请求'
      }
      return
    }
    if (!current() || showResult(id, result)) return
    saveClaim(id, { requestId, claimId: result.claimId, status: 'QUEUED' })
    notice.value = '已受理，正在发放'
    await poll(id, result.claimId, current)
  } finally {
    if (current()) claiming.value = false
  }
}

function formatTime(value) {
  return value ? String(value).replace('T', ' ').slice(0, 16) : '不限'
}

watch(() => route.params.id, (id) => {
  claimVersion++
  claim.value = readClaims()[id] ?? null
  claiming.value = false
  notice.value = ''
  received.value = false
  unavailable.value = false
  load()
}, { immediate: true })

onMounted(() => { clock = setInterval(() => { now.value = Date.now() }, 1000) })
onUnmounted(() => {
  disposed = true
  loadVersion++
  clearInterval(clock)
})
</script>

<template>
  <div class="page d-page">
    <RouterLink to="/coupons" class="d-back">← 返回优惠券</RouterLink>

    <PageState :loading="loading">
      <!-- 库里现在没有可抢的券模板，这条 404 才是常态：要像海报，不像报错 -->
      <section v-if="error" class="panel d-panel">
        <p class="eyebrow">{{ error === 'missing' ? '活动不存在' : '加载失败' }}</p>
        <h1 class="d-h1">
          {{ error === 'missing' ? '这张券，已经不在了。' : '暂时打不开这张券。' }}
        </h1>
        <p class="d-sub">
          {{ error === 'missing'
            ? '可能是活动结束、券被商家下架，或者链接里的编号不对。'
            : '网络或服务没有响应，稍等一会儿再试。' }}
        </p>

        <div class="d-actions">
          <RouterLink v-if="error === 'missing'" class="btn-primary" to="/coupons">看看还能领的券</RouterLink>
          <button v-else type="button" class="btn-primary" @click="load">重新加载</button>
          <RouterLink class="btn-ghost" to="/products">去逛套餐</RouterLink>
        </div>

        <p class="d-note">券的库存随时在变，看到合适的先领进「我的券」。</p>
      </section>

      <section v-else-if="detail" class="panel d-panel">
        <p class="eyebrow">{{ state === 'OFF_SHELF' ? '已下架' : state === 'ENDED' ? '已结束' : state === 'NOT_STARTED' ? '未开始' : '限时秒杀' }}</p>
        <h1 class="d-h1">{{ state === 'OFF_SHELF' ? '活动已下架。' : detail.title }}</h1>
        <p v-if="state !== 'OFF_SHELF'" class="d-sub">{{ detail.merchantName || '平台通用' }} · 领取后在结算页自动抵扣</p>

        <template v-if="state !== 'OFF_SHELF'">
          <!-- 金额黑块：荧光绿数字是这一页唯一的重点 -->
          <div class="d-money">
            <div class="d-money-main">
              <span class="d-money-pre">减</span>
              <span class="d-money-num">¥{{ detail.discountAmount }}</span>
            </div>
            <div class="d-money-side">
              <span class="d-money-cond">满 ¥{{ detail.thresholdAmount }} 可用</span>
              <span v-if="state === 'ENDED'" class="d-money-cd">活动已结束</span>
              <span v-else-if="remaining" class="d-money-cd">{{ state === 'NOT_STARTED' ? '距开始' : '距结束' }} {{ remaining }}</span>
            </div>
          </div>

          <dl class="d-facts">
            <dt>适用门店</dt>
            <dd>{{ detail.merchantName || '平台通用' }}</dd>
            <dt>领券限制</dt>
            <dd>每人最多 {{ detail.perUserLimit }} 张</dd>
            <dt>使用有效期</dt>
            <dd>领取后 {{ detail.validDays }} 天内</dd>
            <dt>活动时间</dt>
            <dd>{{ formatTime(detail.startAt) }} 至 {{ formatTime(detail.endAt) }}</dd>
          </dl>

          <div class="d-actions">
            <button v-if="action" type="button" class="btn-primary d-claim"
                    :disabled="!canClaim" @click="seckill">{{ action }}</button>
            <RouterLink v-if="received" class="btn-ghost" to="/coupons#my-coupons">查看我的券</RouterLink>
          </div>
          <p v-if="notice" class="d-notice" role="status">{{ notice }}</p>
        </template>

        <template v-else>
          <p class="d-sub">同店还有别的券可以领，回列表看看。</p>
          <div class="d-actions">
            <RouterLink class="btn-primary" to="/coupons">看看还能领的券</RouterLink>
            <RouterLink class="btn-ghost" to="/products">去逛套餐</RouterLink>
          </div>
        </template>
      </section>
    </PageState>
  </div>
</template>

<style scoped>
.d-page { max-width: 760px; padding-top: 36px; }
.d-back {
  display: inline-block;
  margin-bottom: 24px;
  color: var(--ink-mute);
  font-size: 14px;
  text-decoration: none;
}
.d-back:hover { color: var(--ink); box-shadow: inset 0 -2px 0 var(--lime); }

.d-panel { padding: clamp(24px, 5vw, 44px); }

.d-h1 {
  margin: 18px 0 0;
  font-size: clamp(28px, 5vw, 42px);
  line-height: 1.2;
  letter-spacing: 0;
}
.d-sub {
  margin: 14px 0 0;
  max-width: 52ch;
  color: var(--ink-soft);
  font-size: 15px;
  line-height: 1.85;
}

/* ---------- 金额黑块 ---------- */
.d-money {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  flex-wrap: wrap;
  margin-top: 28px;
  padding: 20px 24px;
  background: var(--ink);
  color: #fff;
}
.d-money-main { display: flex; align-items: baseline; gap: 8px; }
.d-money-pre { font-size: 16px; color: rgba(255, 255, 255, .72); }
.d-money-num {
  font-family: var(--font-sans);
  font-size: clamp(32px, 6vw, 44px);
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.03em;
  color: var(--lime);
  font-variant-numeric: tabular-nums;
}
.d-money-side { display: flex; flex-direction: column; gap: 4px; text-align: right; }
.d-money-cond { font-size: 13px; color: rgba(255, 255, 255, .78); }
.d-money-cd {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 13px;
  letter-spacing: .04em;
  color: var(--lime);
  font-variant-numeric: tabular-nums;
}

/* ---------- 规格表 ---------- */
.d-facts {
  display: grid;
  grid-template-columns: 120px minmax(0, 1fr);
  margin: 28px 0 0;
  border-top: 2px solid var(--ink);
}
.d-facts dt,
.d-facts dd {
  margin: 0;
  padding: 12px 0;
  border-bottom: 1px solid var(--line);
  font-size: 14px;
  line-height: 1.7;
}
.d-facts dt { color: var(--ink-mute); }
.d-facts dd { color: var(--ink); }

.d-actions { display: flex; flex-wrap: wrap; gap: 12px; margin-top: 28px; }
.d-claim { min-width: 180px; }
/* 未开始 / 已结束：给一块中性灰，而不是把黑按钮压成半透明 */
.d-claim[disabled] {
  opacity: 1;
  background: var(--ink-4);
  border-color: var(--line-2);
  color: var(--ink-mute);
  cursor: not-allowed;
}

.d-notice {
  margin: 16px 0 0;
  padding: 10px 14px;
  border-left: 4px solid var(--lime);
  background: var(--ink-3);
  font-size: 13px;
  color: var(--ink-soft);
}
.d-note { margin: 24px 0 0; font-size: 13px; color: var(--ink-mute); }

@media (max-width: 560px) {
  .d-facts { grid-template-columns: 96px minmax(0, 1fr); }
  .d-money { flex-direction: column; align-items: flex-start; padding: 16px 18px; gap: 8px; }
  .d-money-side { text-align: left; }
  .d-actions { flex-direction: column; align-items: stretch; }
  .d-claim { min-width: 0; }
  .d-actions .btn-ghost { justify-content: center; }
}
</style>
