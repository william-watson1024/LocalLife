<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'
import { usePagedList, fetchAllPages } from '../composables/usePagedList'

const templates = ref([])
const initialLoading = ref(true)
const receiving = ref(null)
const route = useRoute()
const tab = ref('available')
// 一个模板可能领多张，这里记「模板 id → 已领数量」，不能再用 Set 只看有没有领过
const claimedCounts = ref({})
const now = ref(Date.now())

let clock = null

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

const claimed = (t) => claimedCounts.value[t.id] || 0
const limitOf = (t) => Number(t.perUserLimit) || 1
const reached = (t) => claimed(t) >= limitOf(t)
const remain = (t) => (Number(t.totalCount) || 0) - (Number(t.issuedCount) || 0)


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
    const left = Date.parse(t.endAt) - now.value
    return left > 0 ? `距结束 ${formatLeft(left)}` : '活动已结束'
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

function buttonText(t) {
  if (reached(t)) return claimed(t) > 0 ? '已领满' : '已领取'
  if (remain(t) <= 0) return '已领完'
  if (receiving.value === t.id) return '领取中…'
  return claimed(t) > 0 ? '再领一张' : '立即领取'
}

function buttonDisabled(t) {
  return reached(t) || remain(t) <= 0 || receiving.value === t.id
}

/* 券名和适用商家由后端从模板 / 商家表回填；模板被删时退回按面额拼一个名字。 */
function titleOf(c) {
  if (c.title) return c.title
  return `满 ${Number(c.thresholdAmount)} 减 ${Number(c.discountAmount)} 券`
}

// 平台券的 merchantId 为 null：模板卡片上显示短商家名，我的券里显示完整适用范围
function scopeShort(row) {
  if (row?.merchantId == null) return '全平台通用'
  return row.merchantName || '指定门店'
}

function scopeText(c) {
  if (c.merchantId == null) return '全平台通用'
  return c.merchantName ? `仅限「${c.merchantName}」使用` : '仅限指定门店使用'
}

function expireText(c) {
  return String(c.expireAt).replace('T', ' ').slice(0, 16)
}

onMounted(async () => {
  clock = setInterval(() => { now.value = Date.now() }, 1000)
  await firstLoad()
  if (route.hash === '#my-coupons') {
    await nextTick()
    document.getElementById('my-coupons')?.scrollIntoView()
  }
})

onUnmounted(() => {
  clearInterval(clock)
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
                  {{ scopeShort(t) }} ·
                  每人限领 {{ limitOf(t) }} 张 · 已领 {{ claimed(t) }} 张 · 剩余 {{ Math.max(0, remain(t)) }} 张
                </div>
                <div class="ticket-countdown">{{ countdownText(t) }}</div>
              </div>
              <RouterLink class="btn-gold" style="align-self:flex-start;padding:7px 18px;font-size:12px"
                          :to="{ name: 'coupon-detail', params: { id: t.id } }">
                查看活动
              </RouterLink>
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
                  {{ scopeShort(t) }} · 有效期 {{ t.validDays }} 天 · 每人限领 {{ limitOf(t) }} 张 · 已领 {{ claimed(t) }} 张 · 剩余 {{ Math.max(0, remain(t)) }} 张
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

      <div id="my-coupons" class="section">
        <div style="display:flex;align-items:baseline;justify-content:space-between;margin-bottom:18px">
          <h2 style="font-size:20px;margin:0">我的券 <span class="dim" style="font-size:13px">共 {{ loading || initialLoading ? '—' : mineTotal }} 张</span></h2>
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
                  <div class="ticket-title">
                    {{ titleOf(c) }}
                    <span class="coupon-status" :class="{ muted: c.status !== 0 }">{{ statusText[c.status] }}</span>
                  </div>
                  <div class="ticket-meta">
                    {{ scopeText(c) }} · 有效期至 {{ expireText(c) }}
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
.coupon-status {
  display: inline-block;
  margin-left: 8px;
  padding: 1px 7px;
  border: 1px solid rgba(217, 182, 78, .45);
  border-radius: 999px;
  font-family: var(--font-sans);
  font-size: 10px;
  font-weight: 400;
  letter-spacing: .1em;
  color: var(--gold-4);
  vertical-align: 2px;
}
.coupon-status.muted {
  border-color: var(--line-2);
  color: var(--text-3);
}
</style>
