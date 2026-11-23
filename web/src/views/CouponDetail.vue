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
  const time = [Math.floor(seconds / 3600), Math.floor(seconds / 60) % 60, seconds % 60]
  return time.map(part => String(part).padStart(2, '0')).join(':')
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
  <div class="page activity">
    <RouterLink to="/coupons" class="return-link">‹ 返回优惠券</RouterLink>
    <PageState :loading="loading">
      <section v-if="error" class="panel activity-panel">
        <h1>{{ error === 'missing' ? '秒杀活动不存在' : '暂时无法加载活动' }}</h1>
        <button v-if="error === 'retry'" class="btn-gold" @click="load">重新加载</button>
      </section>
      <section v-else-if="detail" class="panel activity-panel">
        <h1>{{ state === 'OFF_SHELF' ? '活动已下架' : detail.title }}</h1>
        <template v-if="state !== 'OFF_SHELF'">
          <p class="offer">减 ¥{{ detail.discountAmount }}<span>满 ¥{{ detail.thresholdAmount }} 可用</span></p>
          <dl class="facts">
            <dt>适用门店</dt><dd>{{ detail.merchantName || '平台通用' }}</dd>
            <dt>领券限制</dt><dd>每人最多 {{ detail.perUserLimit }} 张</dd>
            <dt>使用有效期</dt><dd>领取后 {{ detail.validDays }} 天内</dd>
            <dt>活动时间</dt><dd>{{ formatTime(detail.startAt) }} 至 {{ formatTime(detail.endAt) }}</dd>
          </dl>
          <p v-if="state === 'ENDED'" class="activity-status">活动已结束</p>
          <p v-else-if="remaining" class="activity-status">
            {{ state === 'NOT_STARTED' ? '距开始' : '距结束' }} <time>{{ remaining }}</time>
          </p>
        </template>
        <div class="actions">
          <button v-if="action" class="btn-gold" :disabled="!canClaim" @click="seckill">{{ action }}</button>
          <RouterLink v-if="received" class="btn-ghost" to="/coupons#my-coupons">查看我的券</RouterLink>
        </div>
        <p v-if="notice" class="notice" role="status">{{ notice }}</p>
      </section>
    </PageState>
  </div>
</template>

<style scoped>
.activity { max-width: 760px; padding-top: 36px; }
.return-link { display: inline-block; color: var(--text-2); margin-bottom: 20px; }
.activity-panel { padding: clamp(22px, 5vw, 42px); }
.activity-panel h1 { margin: 0 0 18px; font-size: clamp(22px, 4vw, 34px); }
.offer { color: var(--gold-4); font-size: clamp(26px, 6vw, 42px); font-weight: 700; }
.offer span { display: block; color: var(--text-2); font-size: 14px; font-weight: 400; margin-top: 4px; }
.facts { display: grid; grid-template-columns: max-content 1fr; gap: 10px 16px; margin: 24px 0; }
.facts dt, .notice { color: var(--text-2); }
.facts dd { margin: 0; }
.activity-status { margin: 16px 0; color: var(--gold-4); }
.activity-status time { font-variant-numeric: tabular-nums; }
.actions { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; }
.notice { margin: 12px 0 0; }
</style>
