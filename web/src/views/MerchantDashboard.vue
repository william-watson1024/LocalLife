<script setup>
import { computed, onMounted, ref } from 'vue'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import { usePagedList } from '../composables/usePagedList'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)

const overview = ref({
  todayCount: 0,
  todayAmount: 0,
  weekCount: 0,
  weekAmount: 0,
  totalCount: 0,
  totalAmount: 0
})
const overviewLoading = ref(false)

const pad = (n) => String(n).padStart(2, '0')
const dateText = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')
const money = (v) => Number(v || 0).toFixed(2)
const count = (v) => Number(v || 0)

/* 流水默认看近 30 天（含今天）；清空日期即「全部时间」。
   三组统计卡的口径固定为今日 / 近 7 天 / 累计，不受这个区间影响。 */
function defaultRange() {
  const end = new Date()
  const start = new Date()
  start.setDate(start.getDate() - 29)
  return [dateText(start), dateText(end)]
}

const range = ref(defaultRange())
const preset = ref('30')

const {
  list, total, hasMore, loading, loadingMore, load
} = usePagedList(
  (page, size) => merchantApi.dashboardVerifications({
    page,
    size,
    from: range.value?.[0] || undefined,
    to: range.value?.[1] || undefined
  }),
  20
)

const scopeText = computed(() => {
  const r = range.value
  if (!r || !r[0] || !r[1]) return '全部时间'
  return r[0] === r[1] ? r[0] : `${r[0]} 至 ${r[1]}`
})

async function loadOverview() {
  overviewLoading.value = true
  try {
    const data = await merchantApi.dashboardOverview()
    if (data) overview.value = data
  } catch {
    // 请求层已经提示；统计卡保留上一次的数字，不把页面清空
  } finally {
    overviewLoading.value = false
  }
}

function pickRecent(days) {
  const end = new Date()
  const start = new Date()
  start.setDate(start.getDate() - (days - 1))
  range.value = [dateText(start), dateText(end)]
  preset.value = String(days)
  load(true).catch(() => {})
}

function pickAll() {
  range.value = null
  preset.value = 'all'
  load(true).catch(() => {})
}

function onRangeChange(value) {
  preset.value = value && value[0] ? 'custom' : 'all'
  load(true).catch(() => {})
}

function loadMore() {
  load(false).catch(() => {})
}

async function refresh() {
  // 两个请求互不依赖：一个失败时另一个仍要刷新
  await Promise.allSettled([loadOverview(), load(true)])
}

function codeText(code) {
  const s = String(code || '')
  return /^\d{8}$/.test(s) ? s.slice(0, 4) + ' ' + s.slice(4) : s
}

onMounted(() => {
  if (loggedIn.value) refresh()
})
</script>

<template>
  <MerchantShell wide>
    <MerchantLogin v-if="!loggedIn" @success="refresh" />

    <template v-else>
      <section class="md-head">
        <p class="eyebrow">Dashboard</p>
        <h1 class="md-title">经营数据</h1>
        <p class="md-sub">按核销口径统计本店的到店消费：订单核销后才计入笔数与营收。</p>
        <p class="md-notice">
          <span class="chip">核销口径</span>
          <span>数据来自核销读模型，同步可能有延迟；只统计已完成核销的记录，未核销订单不计入。</span>
        </p>
      </section>

      <section class="md-stats" :class="{ 'is-loading': overviewLoading }">
        <article class="md-stat panel">
          <div class="md-stat-head">
            <span class="md-stat-label">今日核销</span>
            <span class="md-stat-window">00:00 起</span>
          </div>
          <p class="md-stat-amount">¥{{ money(overview.todayAmount) }}</p>
          <p class="md-stat-count"><b>{{ count(overview.todayCount) }}</b> 笔</p>
        </article>

        <article class="md-stat panel">
          <div class="md-stat-head">
            <span class="md-stat-label">近 7 天</span>
            <span class="md-stat-window">含今天</span>
          </div>
          <p class="md-stat-amount">¥{{ money(overview.weekAmount) }}</p>
          <p class="md-stat-count"><b>{{ count(overview.weekCount) }}</b> 笔</p>
        </article>

        <article class="md-stat panel">
          <div class="md-stat-head">
            <span class="md-stat-label">累计</span>
            <span class="md-stat-window">全部已核销</span>
          </div>
          <p class="md-stat-amount">¥{{ money(overview.totalAmount) }}</p>
          <p class="md-stat-count"><b>{{ count(overview.totalCount) }}</b> 笔</p>
        </article>
      </section>

      <section class="md-flow">
        <div class="md-flow-head">
          <div>
            <h2 class="md-flow-title">核销流水</h2>
            <p class="md-scope">当前区间：{{ scopeText }} · 共 {{ total }} 笔</p>
          </div>

          <div class="md-filter">
            <div class="md-presets">
              <span class="chip" :class="{ 'chip-plain': preset !== '7' }"
                    @click="pickRecent(7)">近 7 天</span>
              <span class="chip" :class="{ 'chip-plain': preset !== '30' }"
                    @click="pickRecent(30)">近 30 天</span>
              <span class="chip" :class="{ 'chip-plain': preset !== 'all' }"
                    @click="pickAll">全部时间</span>
            </div>
            <el-date-picker v-model="range" type="daterange" value-format="YYYY-MM-DD"
                            start-placeholder="开始日期" end-placeholder="结束日期"
                            unlink-panels clearable @change="onRangeChange" />
            <button class="btn-ghost btn-sm" :disabled="loading" @click="refresh">刷新</button>
          </div>
        </div>

        <PageState :loading="loading" :empty="!list.length" empty-text="还没有核销记录">
          <div class="md-table-wrap">
            <table class="md-table">
              <thead>
                <tr>
                  <th>核销时间</th>
                  <th>订单号</th>
                  <th>套餐</th>
                  <th>数量</th>
                  <th>实付</th>
                  <th>券码</th>
                  <th>店员</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="r in list" :key="r.orderNo">
                  <td class="md-time">{{ fmt(r.verifiedAt) }}</td>
                  <td class="md-mono">{{ r.orderNo }}</td>
                  <td class="md-product">{{ r.productTitle }}</td>
                  <td class="md-qty">× {{ r.quantity }}</td>
                  <td class="md-amount">¥{{ money(r.payAmount) }}</td>
                  <td class="md-mono">{{ codeText(r.voucherCode) }}</td>
                  <td class="md-staff">{{ r.staffName || '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div v-if="hasMore" class="md-more">
            <button class="btn-ghost" :disabled="loadingMore" @click="loadMore">
              {{ loadingMore ? '加载中…' : `加载更多（共 ${total} 笔）` }}
            </button>
          </div>
          <p v-else-if="list.length" class="md-end">已显示全部 {{ total }} 笔</p>
        </PageState>
      </section>
    </template>
  </MerchantShell>
</template>

<style scoped>
.md-head { padding: 10px 0 0; }
.md-title {
  margin: 14px 0 0;
  font-size: clamp(27px, 4vw, 38px);
  line-height: 1.2;
  letter-spacing: .04em;
}
.md-sub {
  margin: 12px 0 0;
  max-width: 640px;
  font-size: 13px;
  line-height: 1.9;
  color: var(--text-2);
}
.md-notice {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin: 18px 0 0;
  padding: 10px 14px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: rgba(201, 162, 39, .035);
  font-size: 11.5px;
  line-height: 1.8;
  color: var(--text-3);
}

/* ---------- 统计卡 ---------- */
.md-stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
  margin-top: 22px;
  transition: opacity .2s ease;
}
.md-stats.is-loading { opacity: .6; }
.md-stat { padding: 18px 20px; }
.md-stat-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.md-stat-label { font-size: 12px; letter-spacing: .1em; color: var(--text-2); }
.md-stat-window { font-size: 10.5px; letter-spacing: .06em; color: var(--text-3); }
.md-stat-amount {
  margin: 14px 0 0;
  font-family: var(--font-serif);
  font-size: clamp(22px, 3.2vw, 30px);
  line-height: 1.1;
  color: var(--gold-4);
}
.md-stat-count { margin: 8px 0 0; font-size: 12px; letter-spacing: .06em; color: var(--text-3); }
.md-stat-count b { margin-right: 2px; font-size: 15px; font-weight: 600; color: var(--text-1); }

/* ---------- 流水 ---------- */
.md-flow { margin-top: 34px; }
.md-flow-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}
.md-flow-title { margin: 0; font-size: 19px; letter-spacing: .05em; }
.md-scope { margin: 7px 0 0; font-size: 11.5px; letter-spacing: .03em; color: var(--text-3); }
.md-filter { display: flex; align-items: center; gap: 9px; flex-wrap: wrap; }
.md-presets { display: flex; align-items: center; gap: 7px; }
.md-presets .chip { cursor: pointer; user-select: none; }
.md-filter :deep(.el-date-editor) { width: 250px; }

.md-table-wrap {
  overflow-x: auto;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: linear-gradient(180deg, var(--ink-3), var(--ink-2));
}
.md-table { width: 100%; min-width: 880px; border-collapse: collapse; }
.md-table th {
  padding: 13px 16px;
  text-align: left;
  font-size: 10.5px;
  font-weight: 500;
  letter-spacing: .16em;
  color: var(--text-3);
  border-bottom: 1px solid var(--line);
  white-space: nowrap;
}
.md-table td {
  padding: 15px 16px;
  vertical-align: middle;
  border-bottom: 1px solid rgba(255, 255, 255, .05);
  font-size: 13px;
}
.md-table tr:last-child td { border-bottom: none; }
.md-table tbody tr:hover { background: rgba(255, 255, 255, .018); }
.md-time { white-space: nowrap; color: var(--text-2); }
.md-mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  color: var(--text-2);
  white-space: nowrap;
}
.md-product { min-width: 170px; line-height: 1.6; }
/* 店员姓名短，窄屏下别被压成一字一行把整行撑高 */
.md-staff { white-space: nowrap; }
.md-qty { white-space: nowrap; color: var(--text-2); }
.md-amount {
  font-family: var(--font-serif);
  font-size: 16px;
  color: var(--gold-4);
  white-space: nowrap;
}
.md-more { text-align: center; margin-top: 24px; }
.md-end { margin: 20px 0 0; text-align: center; font-size: 11px; letter-spacing: .12em; color: var(--text-3); }

@media (max-width: 760px) {
  .md-stats { grid-template-columns: 1fr; }
  .md-flow-head { align-items: stretch; }
  .md-filter { width: 100%; }
  .md-filter :deep(.el-date-editor) { width: 100%; }
  .md-presets { width: 100%; }
}
</style>
