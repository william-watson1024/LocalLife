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
// 时间统一到分钟：秒对经营决策没有价值，还会把表格撑宽
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')
// 金额带千分位，海报式大数字更易读；表格里同样用这个格式
const money = (v) => Number(v || 0).toLocaleString('zh-CN', {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2
})
const count = (v) => Number(v || 0)
// 0 值不铺荧光绿：绿色只留给真正需要强调的非零数字
const isZero = (v) => !Number(v)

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
        <p class="eyebrow">今日 {{ count(overview.todayCount) }} 笔</p>
        <h1 class="md-title">经营数据</h1>
      </section>

      <section class="md-stats" :class="{ 'is-loading': overviewLoading }">
        <article class="md-stat">
          <div class="md-stat-head">
            <span class="md-stat-label">今日核销</span>
          </div>
          <p class="md-stat-amount" :class="{ 'is-zero': isZero(overview.todayAmount) }">
            <span class="md-currency">¥</span><span class="md-num">{{ money(overview.todayAmount) }}</span>
          </p>
          <p class="md-stat-count"><b>{{ count(overview.todayCount) }}</b> 笔</p>
        </article>

        <article class="md-stat">
          <div class="md-stat-head">
            <span class="md-stat-label">近 7 天</span>
          </div>
          <p class="md-stat-amount" :class="{ 'is-zero': isZero(overview.weekAmount) }">
            <span class="md-currency">¥</span><span class="md-num">{{ money(overview.weekAmount) }}</span>
          </p>
          <p class="md-stat-count"><b>{{ count(overview.weekCount) }}</b> 笔</p>
        </article>

        <article class="md-stat">
          <div class="md-stat-head">
            <span class="md-stat-label">累计</span>
          </div>
          <p class="md-stat-amount" :class="{ 'is-zero': isZero(overview.totalAmount) }">
            <span class="md-currency">¥</span><span class="md-num">{{ money(overview.totalAmount) }}</span>
          </p>
          <p class="md-stat-count"><b>{{ count(overview.totalCount) }}</b> 笔</p>
        </article>
      </section>

      <section class="md-flow">
        <div class="md-flow-head">
          <div>
            <h2 class="md-flow-title">核销流水</h2>
            <p class="md-scope">共 {{ total }} 笔</p>
          </div>

          <div class="md-filter">
            <div class="md-presets">
              <button type="button" class="chip" :class="{ 'chip-plain': preset !== '7' }"
                      @click="pickRecent(7)">近 7 天</button>
              <button type="button" class="chip" :class="{ 'chip-plain': preset !== '30' }"
                      @click="pickRecent(30)">近 30 天</button>
              <button type="button" class="chip" :class="{ 'chip-plain': preset !== 'all' }"
                      @click="pickAll">全部时间</button>
            </div>
            <el-date-picker v-model="range" type="daterange" value-format="YYYY-MM-DD"
                            start-placeholder="开始日期" end-placeholder="结束日期"
                            unlink-panels clearable @change="onRangeChange" />
            <button class="btn-ghost btn-sm" :disabled="loading" @click="refresh">刷新</button>
          </div>
        </div>

        <PageState :loading="loading" :empty="!list.length" empty-text="还没有核销记录">
          <div class="panel md-table-wrap">
            <table class="md-table">
              <thead>
                <tr>
                  <th>核销时间</th>
                  <th>订单号</th>
                  <th>套餐</th>
                  <th class="num">数量</th>
                  <th class="num">实付</th>
                  <th>券码</th>
                  <th>店员</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="r in list" :key="r.orderNo">
                  <td class="md-time md-c-time">{{ fmt(r.verifiedAt) }}</td>
                  <td class="md-mono md-c-no">{{ r.orderNo }}</td>
                  <td class="md-product md-c-product">{{ r.productTitle }}</td>
                  <td class="num md-qty md-c-qty">× {{ r.quantity }}</td>
                  <td class="num md-amount md-c-amount">¥{{ money(r.payAmount) }}</td>
                  <td class="md-mono md-c-code">{{ codeText(r.voucherCode) }}</td>
                  <td class="md-staff md-c-staff">{{ r.staffName || '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>

          <div v-if="hasMore" class="md-more">
            <button class="btn-ghost" :disabled="loadingMore" @click="loadMore">
              {{ loadingMore ? '加载中…' : `加载更多（共 ${total} 笔）` }}
            </button>
          </div>
        </PageState>
      </section>
    </template>
  </MerchantShell>
</template>

<style scoped>
.md-head { padding-top: 8px; }
.md-title {
  margin: 16px 0 0;
  font-size: clamp(30px, 4.4vw, 44px);
  line-height: 1.12;
  letter-spacing: 0;
}

/* ---------- KPI：数字压在荧光绿底条上 ---------- */
.md-stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  margin-top: 28px;
  border: 2px solid var(--ink);
  background: var(--ink-1);
  transition: opacity .2s ease;
}
.md-stats.is-loading { opacity: .55; }
.md-stat {
  padding: 24px;
  border-left: 1px solid var(--line);
}
.md-stat:first-child { border-left: 0; }
.md-stat-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
}
.md-stat-label { font-size: 14px; font-weight: 700; letter-spacing: .04em; color: var(--ink); }
.md-stat-amount {
  display: flex;
  align-items: baseline;
  gap: 4px;
  margin: 16px 0 0;
  font-variant-numeric: tabular-nums;
}
.md-currency { font-size: 20px; font-weight: 800; }
.md-num {
  padding: 0 8px;
  font-size: clamp(28px, 3.4vw, 40px);
  font-weight: 800;
  line-height: 1.16;
  letter-spacing: -.02em;
  background: var(--lime);
  color: var(--ink);
}
/* 0 值不铺荧光绿：绿色只留给真正需要强调的非零数字 */
.md-stat-amount.is-zero .md-currency { color: var(--text-3); }
.md-stat-amount.is-zero .md-num { background: var(--ink-4); color: var(--text-3); }
.md-stat-count { margin: 12px 0 0; font-size: 13px; color: var(--text-3); }
.md-stat-count b {
  margin-right: 3px;
  font-size: 16px;
  font-weight: 800;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}

/* ---------- 流水 ---------- */
.md-flow { margin-top: 40px; }
.md-flow-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.md-flow-title { margin: 0; font-size: 22px; letter-spacing: 0; }
.md-scope { margin: 8px 0 0; font-size: 13px; color: var(--text-3); }
.md-filter { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.md-presets { display: flex; align-items: center; gap: 8px; }
.md-presets .chip { user-select: none; }
.md-filter :deep(.el-date-editor) { width: 250px; }

.md-table-wrap {
  overflow-x: auto;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.md-table { width: 100%; min-width: 880px; border-collapse: collapse; }
.md-table th {
  padding: 12px 16px;
  text-align: left;
  background: var(--ink-3);
  border-bottom: 1px solid var(--ink);
  border-right: 1px solid var(--line);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .06em;
  color: var(--ink);
  white-space: nowrap;
}
.md-table th:last-child { border-right: 0; }
.md-table td {
  padding: 16px;
  vertical-align: middle;
  border-bottom: 1px solid var(--line);
  border-right: 1px solid var(--line);
  font-size: 14px;
}
.md-table td:last-child { border-right: 0; }
.md-table tbody tr:last-child td { border-bottom: 0; }
.md-table tbody tr:hover { background: rgba(217, 255, 74, .22); }
.md-table .num {
  text-align: right;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.md-time { white-space: nowrap; color: var(--text-2); font-variant-numeric: tabular-nums; }
.md-mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 13px;
  color: var(--text-2);
  white-space: nowrap;
}
.md-product { min-width: 170px; line-height: 1.6; }
/* 店员姓名短，窄屏下别被压成一字一行把整行撑高 */
.md-staff { white-space: nowrap; }
.md-qty { color: var(--text-2); }
.md-amount { font-weight: 800; color: var(--ink); }
.md-more { text-align: center; margin-top: 24px; }

@media (max-width: 760px) {
  .md-stats { grid-template-columns: 1fr; }
  .md-stat { border-left: 0; border-top: 1px solid var(--line); }
  .md-stat:first-child { border-top: 0; }
  .md-flow-head { align-items: stretch; }
  .md-filter { width: 100%; }
  .md-filter :deep(.el-date-editor) { width: 100%; }
  .md-presets { width: 100%; }
}

/* ---------- 窄屏：流水转卡片，套餐 + 实付打头，订单号降到末行 ---------- */
@media (max-width: 1019px) {
  .md-table-wrap { overflow: visible; }
  .md-table { min-width: 0; display: block; }
  .md-table thead { display: none; }
  .md-table tbody { display: block; }
  .md-table tr {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    grid-template-areas:
      "product amount"
      "time    qty"
      "code    staff"
      "no      no";
    gap: 8px 12px;
    padding: 14px 16px;
    border-bottom: 1px solid var(--line);
  }
  .md-table tbody tr:last-child { border-bottom: 0; }
  .md-table td {
    display: block;
    padding: 0;
    border: none;
    text-align: left;
  }
  .md-c-product { grid-area: product; }
  .md-c-amount { grid-area: amount; }
  .md-c-time { grid-area: time; }
  .md-c-qty { grid-area: qty; }
  .md-c-code { grid-area: code; }
  .md-c-staff { grid-area: staff; }
  .md-c-no { grid-area: no; }
  .md-product { min-width: 0; font-size: 16px; font-weight: 600; }
  .md-c-amount { text-align: right; }
  .md-c-staff { text-align: right; }
  .md-c-no { font-size: 11px; white-space: normal; overflow-wrap: anywhere; }
  .md-c-time { font-size: 13px; color: var(--ink-mute); }
}
</style>
