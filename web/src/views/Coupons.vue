<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { auth } from '../store/auth'
import PageState from '../components/PageState.vue'
import { usePagedList, fetchAllPages } from '../composables/usePagedList'

const templates = ref([])
const initialLoading = ref(true)
const receiving = ref(null)
const claiming = ref(null)
// 同一用户在当前标签页刷新或返回时，继续使用未完成的 requestId。
const claimStorageKey = auth.user?.userId == null ? null : `ll_seckill_claims:${auth.user.userId}`
const flashClaims = ref(readFlashClaims())
const tab = ref('available')
// 一个模板可能领多张，这里记「模板 id → 已领数量」，不能再用 Set 只看有没有领过
const claimedCounts = ref({})
const now = ref(Date.now())

let clock = null
let disposed = false

const statusText = { 0: '未使用', 1: '已锁定', 2: '已使用', 3: '已过期' }

const statusFilter = computed(() => {
  if (tab.value === 'available') return '0'
  if (tab.value === 'used') return '2,3'
  return ''
})

const {
  list: mine, total: mineTotal, hasMore, loading, loadingMore, load: loadMine
} = usePagedList((page, size) => api.myCoupons({ status: statusFilter.value, page, size }), 10)

const flashTemplates = computed(() => templates.value.filter((t) => t.saleMode === 2))
const normalTemplates = computed(() => templates.value.filter((t) => t.saleMode !== 2))

async function loadTemplates() {
  templates.value = await fetchAllPages((page, size) => api.couponTemplates({ page, size }))
}

async function loadOwned() {
  const all = await fetchAllPages((page, size) => api.myCoupons({ page, size }))
  const counts = {}
  for (const c of all) counts[c.templateId] = (counts[c.templateId] || 0) + 1
  claimedCounts.value = counts
}

async function refreshAll() {
  await Promise.all([loadTemplates(), loadOwned(), loadMine(true)])
}

async function firstLoad() {
  initialLoading.value = true
  try {
    await refreshAll()
  } finally {
    initialLoading.value = false
  }
}

function pickTab(value) {
  tab.value = value
  loadMine(true)
}

const isFlash = (t) => t.saleMode === 2
const claimed = (t) => claimedCounts.value[t.id] || 0
const limitOf = (t) => Number(t.perUserLimit) || 1
const reached = (t) => claimed(t) >= limitOf(t)
const remain = (t) => (Number(t.totalCount) || 0) - (Number(t.issuedCount) || 0)

function flashState(t) {
  if (t.startAt && now.value < Date.parse(t.startAt)) return 'NOT_STARTED'
  if (t.endAt && now.value >= Date.parse(t.endAt)) return 'ENDED'
  if (reached(t)) return 'OWNED'
  if (remain(t) <= 0) return 'SOLD_OUT'
  return 'READY'
}

function pad(n) {
  return String(n).padStart(2, '0')
}

function formatLeft(ms) {
  const total = Math.max(0, Math.floor(ms / 1000))
  const days = Math.floor(total / 86400)
  const hours = Math.floor((total % 86400) / 3600)
  const minutes = Math.floor((total % 3600) / 60)
  const seconds = total % 60
  if (days > 0) return `${days} 天 ${pad(hours)}:${pad(minutes)}:${pad(seconds)}`
  return `${pad(hours)}:${pad(minutes)}:${pad(seconds)}`
}

function countdownText(t) {
  if (t.startAt && now.value < Date.parse(t.startAt)) {
    return `距开始 ${formatLeft(Date.parse(t.startAt) - now.value)}`
  }
  if (t.endAt) {
    return `距结束 ${formatLeft(Date.parse(t.endAt) - now.value)}`
  }
  return ''
}

async function receive(t) {
  receiving.value = t.id
  try {
    await api.receiveCoupon(t.id)
    ElMessage.success('领取成功')
    await refreshAll()
  } catch { /* 已提示 */ } finally {
    receiving.value = null
  }
}

function newRequestId() {
  if (globalThis.crypto?.randomUUID) return globalThis.crypto.randomUUID()
  return `claim-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function reasonText(reason) {
  const map = {
    SOLD_OUT: '该券已抢完',
    ENDED: '活动已结束',
    OFF_SHELF: '活动已下架',
    LIMIT_REACHED: '已达到领取上限',
    TIMEOUT: '发放超时，请稍后到「我的券」查看',
    SEND_FAILED: '抢购失败，请稍后重试'
  }
  return map[reason] || '领取失败，请稍后重试'
}

async function pollClaim(claimId, templateId) {
  // 先密后疏：consumer 正常是毫秒级，10 秒还没结果就提示稍后看我的券
  for (let i = 0; i < 20; i++) {
    await sleep(500)
    if (disposed) return
    let state
    try {
      state = await api.seckillClaim(claimId)
    } catch {
      continue
    }
    if (disposed) return
    if (state.status === 'SUCCESS') {
      clearFlashClaim(templateId)
      ElMessage.success('已抢到，去「我的券」看看')
      await refreshAll()
      return
    }
    if (state.status === 'FAILED') {
      clearFlashClaim(templateId)
      ElMessage.warning(reasonText(state.reason))
      await refreshAll()
      return
    }
    if (state.status === 'UNKNOWN' && i >= 6) break
  }
  ElMessage.info('已受理，正在发放，请稍后到「我的券」查看')
  await refreshAll()
}

function readFlashClaims() {
  if (!claimStorageKey) return {}
  try {
    const saved = JSON.parse(sessionStorage.getItem(claimStorageKey) ?? '{}')
    return saved && typeof saved === 'object' && !Array.isArray(saved) ? saved : {}
  } catch {
    return {}
  }
}

function saveFlashClaims() {
  if (!claimStorageKey) return
  try {
    if (Object.keys(flashClaims.value).length) {
      sessionStorage.setItem(claimStorageKey, JSON.stringify(flashClaims.value))
    } else {
      sessionStorage.removeItem(claimStorageKey)
    }
  } catch { /* 会话存储不可用时保留当前页的请求 */ }
}

function setFlashClaim(templateId, value) {
  flashClaims.value = { ...flashClaims.value, [templateId]: value }
  saveFlashClaims()
}

function clearFlashClaim(templateId) {
  if (!flashClaims.value[templateId]) return
  const next = { ...flashClaims.value }
  delete next[templateId]
  flashClaims.value = next
  saveFlashClaims()
}

async function seckill(t) {
  if (claiming.value) return
  const current = flashClaims.value[t.id]
  claiming.value = t.id

  try {
    if (current?.claimId) {
      ElMessage.info('已受理，正在确认发放结果')
      await pollClaim(current.claimId, t.id)
      return
    }

    const requestId = current?.requestId || newRequestId()
    setFlashClaim(t.id, { requestId, claimId: null, status: 'UNKNOWN' })
    let res
    try {
      res = await api.seckillCoupon(t.id, requestId)
    } catch (error) {
      if (disposed) return
      if ([400, 401, 403, 404, 1000].includes(error.code) || (error.code === 429 && !current)) {
        clearFlashClaim(t.id)
      } else if (error.code !== 429) {
        ElMessage.info('结果未知，请再点一次；会沿用原请求，不会重复领券')
      }
      return
    }
    if (disposed) return
    if (res.status === 'SUCCESS') {
      clearFlashClaim(t.id)
      ElMessage.success('已抢到')
      await refreshAll()
      return
    }
    if (res.status === 'FAILED') {
      clearFlashClaim(t.id)
      ElMessage.warning(reasonText(res.reason))
      await refreshAll()
      return
    }
    setFlashClaim(t.id, { requestId, claimId: res.claimId, status: 'QUEUED' })
    ElMessage.info('已受理，正在发放')
    await pollClaim(res.claimId, t.id)
  } catch {
    // 列表刷新失败已由请求层提示。
  } finally {
    claiming.value = null
  }
}

function buttonText(t) {
  if (isFlash(t)) {
    if (claiming.value === t.id) return '抢购中…'
    const tracked = flashClaims.value[t.id]
    if (tracked?.status === 'QUEUED') return '已受理'
    if (tracked?.status === 'UNKNOWN') return '重试'
    const state = flashState(t)
    if (state === 'NOT_STARTED') return '未开始'
    if (state === 'ENDED') return '已结束'
    if (state === 'OWNED') return '已领满'
    if (state === 'SOLD_OUT') return '已抢完'
    return claimed(t) > 0 ? '再抢一张' : '立即抢'
  }
  if (reached(t)) return claimed(t) > 0 ? '已领满' : '已领取'
  if (remain(t) <= 0) return '已领完'
  if (receiving.value === t.id) return '领取中…'
  return claimed(t) > 0 ? '再领一张' : '立即领取'
}

function buttonDisabled(t) {
  if (isFlash(t)) {
    if (claiming.value === t.id) return true
    const tracked = flashClaims.value[t.id]
    // 已受理/结果未知时允许点击：只查原 claim 或用原 requestId 重试，不会新开一次
    if (tracked?.claimId || tracked?.status === 'UNKNOWN') return false
    return flashState(t) !== 'READY'
  }
  return reached(t) || remain(t) <= 0 || receiving.value === t.id
}

onMounted(() => {
  firstLoad()
  clock = setInterval(() => { now.value = Date.now() }, 1000)
})

onUnmounted(() => {
  disposed = true
  if (clock) clearInterval(clock)
})
</script>

<template>
  <div class="page">
    <section style="padding:40px 0 30px">
      <p class="eyebrow">Privileges</p>
      <h1 class="hero-title" style="font-size:clamp(30px,4vw,46px);margin-top:14px">
        会员<span class="gold-text">礼遇</span>
      </h1>
      <p class="hero-sub">领券即享，结算自动抵扣。</p>
    </section>

    <PageState :loading="initialLoading" :empty="!templates.length && !mine.length" empty-text="暂无可领取的券">
      <div v-if="flashTemplates.length" class="section" style="margin-top:0">
        <h2 style="font-size:20px;margin:0 0 18px">
          限时秒杀 <span class="dim" style="font-size:12px">手慢无</span>
        </h2>
        <div class="tickets">
          <div v-for="t in flashTemplates" :key="t.id" class="ticket flash"
               :class="{ owned: reached(t), 'sold-out': remain(t) <= 0 }">
            <div class="ticket-left">
              <div class="ticket-amount"><small>¥</small>{{ t.discountAmount }}</div>
              <div class="ticket-cond">满 {{ t.thresholdAmount }} 可用</div>
            </div>
            <span class="ticket-notch"></span>
            <span class="ticket-notch b"></span>
            <div class="ticket-right">
              <div>
                <div class="ticket-title">
                  {{ t.title }}
                  <span class="flash-badge">秒杀</span>
                </div>
                <div class="ticket-meta">
                  每人限领 {{ limitOf(t) }} 张 · 已领 {{ claimed(t) }} 张 · 剩余 {{ Math.max(0, remain(t)) }} 张
                </div>
                <div class="ticket-countdown">{{ countdownText(t) }}</div>
              </div>
              <button class="btn-gold" style="align-self:flex-start;padding:7px 18px;font-size:12px"
                      :disabled="buttonDisabled(t)"
                      @click="seckill(t)">
                {{ buttonText(t) }}
              </button>
            </div>
          </div>
        </div>
      </div>

      <div v-if="normalTemplates.length" class="section" :style="{ marginTop: flashTemplates.length ? null : '0' }">
        <h2 style="font-size:20px;margin:0 0 18px">可领取</h2>
        <div class="tickets">
          <div v-for="t in normalTemplates" :key="t.id" class="ticket"
               :class="{ owned: reached(t), 'sold-out': remain(t) <= 0 }">
            <div class="ticket-left">
              <div class="ticket-amount"><small>¥</small>{{ t.discountAmount }}</div>
              <div class="ticket-cond">满 {{ t.thresholdAmount }} 可用</div>
            </div>
            <span class="ticket-notch"></span>
            <span class="ticket-notch b"></span>
            <div class="ticket-right">
              <div>
                <div class="ticket-title">{{ t.title }}</div>
                <div class="ticket-meta">
                  有效期 {{ t.validDays }} 天 · 每人限领 {{ limitOf(t) }} 张 · 已领 {{ claimed(t) }} 张 · 剩余 {{ Math.max(0, remain(t)) }} 张
                </div>
              </div>
              <button class="btn-gold" style="align-self:flex-start;padding:7px 18px;font-size:12px"
                      :disabled="buttonDisabled(t)"
                      @click="receive(t)">
                {{ buttonText(t) }}
              </button>
            </div>
          </div>
        </div>
      </div>

      <div class="section">
        <div style="display:flex;align-items:baseline;justify-content:space-between;margin-bottom:18px">
          <h2 style="font-size:20px;margin:0">我的券 <span class="dim" style="font-size:13px">共 {{ mineTotal }} 张</span></h2>
          <div style="display:flex;gap:10px">
            <span class="chip" :class="{ 'chip-plain': tab !== 'available' }" style="cursor:pointer"
                  @click="pickTab('available')">可用</span>
            <span class="chip" :class="{ 'chip-plain': tab !== 'used' }" style="cursor:pointer"
                  @click="pickTab('used')">已用 / 过期</span>
            <span class="chip" :class="{ 'chip-plain': tab !== 'all' }" style="cursor:pointer"
                  @click="pickTab('all')">全部</span>
          </div>
        </div>

        <PageState :loading="loading" :empty="!mine.length" empty-text="这里还是空的">
          <div class="tickets">
            <div v-for="c in mine" :key="c.id" class="ticket" :class="{ owned: c.status !== 0 }">
              <div class="ticket-left">
                <div class="ticket-amount"><small>¥</small>{{ c.discountAmount }}</div>
                <div class="ticket-cond">满 {{ c.thresholdAmount }} 可用</div>
              </div>
              <span class="ticket-notch"></span>
              <span class="ticket-notch b"></span>
              <div class="ticket-right">
                <div>
                  <div class="ticket-title">{{ statusText[c.status] }}</div>
                  <div class="ticket-meta">
                    有效期至 {{ String(c.expireAt).replace('T', ' ').slice(0, 16) }}
                  </div>
                </div>
              </div>
            </div>
          </div>

          <div v-if="hasMore" style="text-align:center;margin-top:26px">
            <button class="btn-ghost" :disabled="loadingMore" @click="loadMine(false)">
              {{ loadingMore ? '加载中…' : '加载更多' }}
            </button>
          </div>
        </PageState>
      </div>
    </PageState>
  </div>
</template>

<style scoped>
.ticket.flash {
  border-color: rgba(217, 182, 78, .28);
  background:
    radial-gradient(420px 180px at 100% 0, rgba(217, 182, 78, .12), transparent 70%),
    linear-gradient(180deg, var(--ink-3), var(--ink-2));
}
.flash-badge {
  display: inline-block;
  margin-left: 8px;
  padding: 2px 7px;
  border: 1px solid rgba(217, 182, 78, .45);
  border-radius: 999px;
  font-size: 10px;
  letter-spacing: .14em;
  color: var(--gold-4);
  vertical-align: 2px;
}
.ticket-countdown {
  margin-top: 6px;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 11.5px;
  letter-spacing: .04em;
  color: var(--gold-3);
}
</style>
