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

const tabs = [
  { key: 'available', label: '可用' },
  { key: 'used', label: '已用 / 过期' },
  { key: 'all', label: '全部' }
]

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

// 剩余张数单独一行，数字多也不把券名挤变形
function remainText(t) {
  const left = Math.max(0, remain(t))
  return left > 0 ? `剩余 ${left} 张` : '已领完'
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
  <div class="page c-page">
    <header class="c-head">
      <p class="eyebrow">本周可领</p>
      <h1 class="c-h1">领一张，<span class="accent-text">省一笔</span>。</h1>
      <p class="c-sub">领取后在结算页自动抵扣；每种券的领取上限和有效期都不同，票面上写着。</p>
    </header>

    <PageState :loading="initialLoading" :empty="!templates.length && !mine.length" empty-text="暂时没有可领取的券">
      <section v-if="flashTemplates.length" class="c-sec">
        <div class="c-sec-head">
          <h2 class="c-h2">限时秒杀</h2>
          <span class="c-sec-note">共 {{ flashTemplates.length }} 张 · 倒计时结束即下架</span>
        </div>
        <div class="tickets c-tickets">
          <article v-for="t in flashTemplates" :key="t.id" class="ticket c-ticket"
                   :class="{ owned: reached(t), 'sold-out': remain(t) <= 0 }">
            <div class="ticket-left">
              <div class="ticket-amount"><small>¥</small>{{ t.discountAmount }}</div>
              <div class="ticket-cond">满 {{ t.thresholdAmount }} 可用</div>
            </div>
            <span class="ticket-notch"></span>
            <span class="ticket-notch b"></span>
            <div class="ticket-right">
              <div class="c-ticket-main">
                <h3 class="ticket-title">
                  {{ t.title }}
                  <span class="c-flash">秒杀</span>
                </h3>
                <p class="ticket-meta">{{ scopeShort(t) }}</p>
                <p class="ticket-meta">每人限领 {{ limitOf(t) }} 张 · {{ remainText(t) }}</p>
                <p class="c-countdown">{{ countdownText(t) }}</p>
              </div>
              <RouterLink class="btn-ghost btn-sm c-claim" :to="{ name: 'coupon-detail', params: { id: t.id } }">
                查看活动
              </RouterLink>
            </div>
          </article>
        </div>
      </section>

      <section v-if="normalTemplates.length" class="c-sec">
        <div class="c-sec-head">
          <h2 class="c-h2">可领取</h2>
          <span class="c-sec-note">共 {{ normalTemplates.length }} 张</span>
        </div>
        <div class="tickets c-tickets">
          <article v-for="t in normalTemplates" :key="t.id" class="ticket c-ticket"
                   :class="{ owned: reached(t), 'sold-out': remain(t) <= 0 }">
            <div class="ticket-left">
              <div class="ticket-amount"><small>¥</small>{{ t.discountAmount }}</div>
              <div class="ticket-cond">满 {{ t.thresholdAmount }} 可用</div>
            </div>
            <span class="ticket-notch"></span>
            <span class="ticket-notch b"></span>
            <div class="ticket-right">
              <div class="c-ticket-main">
                <h3 class="ticket-title">{{ t.title }}</h3>
                <p class="ticket-meta">{{ scopeShort(t) }} · 有效期 {{ t.validDays }} 天</p>
                <p class="ticket-meta">每人限领 {{ limitOf(t) }} 张 · {{ remainText(t) }}</p>
              </div>
              <button type="button" class="btn-primary btn-sm c-claim"
                      :disabled="buttonDisabled(t)" @click="receive(t)">
                {{ buttonText(t) }}
              </button>
            </div>
          </article>
        </div>
      </section>

      <section id="my-coupons" class="c-sec c-mine">
        <div class="c-sec-head is-mine">
          <h2 class="c-h2">我的券<span class="c-sec-note">共 {{ loading || initialLoading ? '—' : mineTotal }} 张</span></h2>
          <div class="c-tabs" role="group" aria-label="按状态筛选我的券">
            <button v-for="tb in tabs" :key="tb.key" type="button" class="c-tab"
                    :class="{ on: tab === tb.key }" :aria-pressed="tab === tb.key"
                    @click="pickTab(tb.key)">
              {{ tb.label }}
            </button>
          </div>
        </div>

        <PageState :loading="loading" :empty="!mine.length" empty-text="这里还没有券，先领一张试试">
          <div class="tickets c-tickets">
            <article v-for="c in mine" :key="c.id" class="ticket c-ticket"
                     :class="{ owned: c.status !== 0, 'is-past': c.status !== 0 }">
              <div class="ticket-left">
                <div class="ticket-amount"><small>¥</small>{{ c.discountAmount }}</div>
                <div class="ticket-cond">满 {{ c.thresholdAmount }} 可用</div>
              </div>
              <span class="ticket-notch"></span>
              <span class="ticket-notch b"></span>
              <div class="ticket-right">
                <div class="c-ticket-main">
                  <h3 class="ticket-title">
                    {{ titleOf(c) }}
                    <span class="c-status" :class="{ 'is-past': c.status !== 0 }">{{ statusText[c.status] }}</span>
                  </h3>
                  <p class="ticket-meta">{{ scopeText(c) }}</p>
                  <p class="ticket-meta">有效期至 {{ expireText(c) }}</p>
                </div>
              </div>
            </article>
          </div>

          <div v-if="hasMore" class="c-more">
            <button class="btn-ghost" :disabled="loadingMore" @click="loadMine(false)">
              {{ loadingMore ? '加载中…' : '加载更多' }}
            </button>
          </div>
        </PageState>
      </section>
    </PageState>
  </div>
</template>

<style scoped>
.c-page { padding-top: 36px; }

/* ---------- 标题区 ---------- */
.c-head { max-width: 720px; }
.c-h1 {
  margin: 16px 0 0;
  font-size: clamp(32px, 4.4vw, 46px);
  line-height: 1.14;
  letter-spacing: 0;
}
.c-sub { margin: 16px 0 0; color: var(--ink-mute); font-size: 15px; line-height: 1.8; }

/* ---------- 分区标题：顶部 2px 黑线，像报纸分栏 ---------- */
.c-sec { margin-top: 40px; }
.c-sec-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding-top: 14px;
  border-top: 2px solid var(--ink);
  margin-bottom: 20px;
}
.c-h2 {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin: 0;
  font-size: 24px;
  line-height: 1.3;
}
.c-sec-note { font-family: var(--font-sans); font-size: 12px; font-weight: 400; color: var(--ink-mute); }

/* ---------- 票根 ---------- */
/* 两列刚好放下券名和一行规则；窄了就退回单列，宁可长也不挤 */
.c-tickets { grid-template-columns: repeat(2, minmax(0, 1fr)); }
/* 票根右侧改成一行：左边券面信息，右边领取按钮，和海报里那张横票一致 */
.c-ticket .ticket-right {
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 18px;
}
.c-ticket-main { min-width: 0; }
.c-ticket .ticket-title { margin: 0; line-height: 1.4; }
.c-ticket .ticket-meta { margin: 6px 0 0; font-size: 13px; line-height: 1.7; }

.c-claim { flex: 0 0 auto; }
.c-flash {
  display: inline-block;
  margin-left: 8px;
  padding: 1px 6px;
  background: var(--lime);
  border: 0;
  font-family: var(--font-sans);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: .04em;
  color: var(--ink);
  vertical-align: 2px;
}
.c-countdown {
  margin: 8px 0 0;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--ink-soft);
  font-variant-numeric: tabular-nums;
}

/* 已领满 / 已用：褪成灰票，但文字保持可读（不用 .5 透明度） */
.c-tickets .ticket.owned { opacity: .72; }
.c-tickets .ticket.owned .ticket-title { color: var(--ink-soft); }
/* 我的券里的已用 / 过期：靠灰底和灰印章表示状态，日期仍然要看得清 */
.c-tickets .ticket.is-past { opacity: 1; }
.c-tickets .ticket.is-past .ticket-meta { color: var(--ink-mute); }

.c-status {
  display: inline-block;
  margin-left: 8px;
  padding: 1px 6px;
  border: 1.5px solid var(--ink);
  background: var(--lime);
  font-family: var(--font-sans);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: .02em;
  color: var(--ink);
  vertical-align: 2px;
}
.c-status.is-past { background: transparent; border-color: var(--line-2); color: var(--ink-mute); }

/* ---------- 我的券 ---------- */
.c-sec-head.is-mine { flex-wrap: wrap; row-gap: 12px; }
.c-tabs {
  display: flex;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.c-tab {
  padding: 7px 15px;
  border: 0;
  border-right: 2px solid var(--ink);
  border-radius: 0;
  background: #fff;
  color: var(--ink);
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .02em;
  cursor: pointer;
  transition: background .16s ease, color .16s ease;
}
.c-tab:last-child { border-right: 0; }
.c-tab:hover { background: var(--lime); }
.c-tab.on { background: var(--ink); color: #fff; }

.c-more { display: flex; justify-content: center; margin-top: 28px; }

/* ---------- 响应式 ---------- */
@media (max-width: 1100px) {
  .c-tickets { grid-template-columns: minmax(0, 1fr); }
}

@media (max-width: 560px) {
  .c-head { max-width: none; }
  .c-sub { font-size: 14px; }
  .c-h1 { font-size: clamp(28px, 8vw, 34px); }
  .c-sec { margin-top: 32px; }
  .c-sec-head { flex-wrap: wrap; row-gap: 10px; }
  .c-h2 { font-size: 21px; }
  .c-ticket .ticket-title { font-size: 17px; }
  .c-ticket .ticket-right { flex-direction: column; align-items: stretch; gap: 12px; padding: 14px; }
  .c-claim { align-self: stretch; }
  .c-tabs { width: 100%; }
  .c-tab { flex: 1; padding: 7px 8px; font-size: 12px; }
}
</style>
