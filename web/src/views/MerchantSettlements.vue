<script setup>
import { computed, onMounted, ref } from 'vue'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 0, label: '待打款' },
  { value: 1, label: '已打款' }
]

const STATUS = {
  0: { text: '待打款', cls: 'status-10' },
  1: { text: '已打款', cls: 'status-20' }
}

const summary = ref({
  pendingAmount: 0,
  pendingCount: 0,
  paidAmount: 0,
  paidCount: 0,
  monthVerifiedCount: 0,
  monthVerifiedAmount: 0
})
const summaryLoading = ref(false)
const status = ref('')
const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
let loadSeq = 0

const money = (v) => Number(v || 0).toFixed(2)
const count = (v) => Number(v || 0)
const dayText = (v) => (v ? String(v).slice(0, 10) : '—')
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

function percent(v) {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v) * 100
  if (Number.isNaN(n)) return String(v)
  return n.toFixed(2).replace(/\.?0+$/, '') + '%'
}

function currentParams() {
  return {
    status: status.value === '' ? undefined : status.value,
    page: page.value,
    size: size.value
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const res = await merchantApi.settlements(currentParams())
    // 快速切筛选 / 翻页时只让最后一次请求落地
    if (seq !== loadSeq) return
    list.value = res.records
    total.value = res.total
  } catch {
    // 请求层已经提示；保留当前列表，不把页面清空
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function loadSummary() {
  summaryLoading.value = true
  try {
    const data = await merchantApi.settlementSummary()
    if (data) summary.value = data
  } catch {
    // 请求层已经提示；统计卡保留上一次的数字
  } finally {
    summaryLoading.value = false
  }
}

function refresh() {
  loadSummary()
  load()
}

function search() {
  page.value = 1
  load()
}

function reset() {
  status.value = ''
  page.value = 1
  load()
}

function onPage(p) {
  if (p === page.value) return
  page.value = p
  load()
}

function onSize(s) {
  if (s === size.value) return
  size.value = s
  page.value = 1
  load()
}

onMounted(() => {
  if (loggedIn.value) refresh()
})
</script>

<template>
  <MerchantShell wide>
    <MerchantLogin v-if="!loggedIn" @success="refresh" />

    <template v-else>
      <section class="ms-head">
        <p class="eyebrow">Settlement</p>
        <h1 class="ms-title">结算账单</h1>
        <p class="ms-sub">
          按核销日归集本店已核销订单的实付金额，扣除平台佣金后即为应结金额。
        </p>
        <p class="ms-notice">
          <span class="chip">只记账</span>
          <span>平台只记录账单与打款状态，不做线上资金划转；打款进度以平台线下到账为准。</span>
        </p>
      </section>

      <section class="ms-stats" :class="{ 'is-loading': summaryLoading }">
        <article class="ms-stat panel">
          <div class="ms-stat-head">
            <span class="ms-stat-label">待打款</span>
            <span class="ms-stat-window">应结金额</span>
          </div>
          <p class="ms-stat-amount">¥{{ money(summary.pendingAmount) }}</p>
          <p class="ms-stat-meta"><b>{{ count(summary.pendingCount) }}</b> 笔账单</p>
        </article>

        <article class="ms-stat panel">
          <div class="ms-stat-head">
            <span class="ms-stat-label">已打款</span>
            <span class="ms-stat-window">累计</span>
          </div>
          <p class="ms-stat-amount">¥{{ money(summary.paidAmount) }}</p>
          <p class="ms-stat-meta"><b>{{ count(summary.paidCount) }}</b> 笔账单</p>
        </article>

        <article class="ms-stat panel">
          <div class="ms-stat-head">
            <span class="ms-stat-label">本月核销</span>
            <span class="ms-stat-window">核销口径</span>
          </div>
          <p class="ms-stat-amount">¥{{ money(summary.monthVerifiedAmount) }}</p>
          <p class="ms-stat-meta"><b>{{ count(summary.monthVerifiedCount) }}</b> 笔已核销</p>
        </article>
      </section>

      <div class="ms-toolbar">
        <el-select v-model="status" class="ms-status" placeholder="全部状态">
          <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                     :label="s.label" :value="s.value" />
        </el-select>
        <div class="ms-toolbar-actions">
          <button class="btn-gold" @click="search">查询</button>
          <button class="btn-ghost" @click="reset">重置</button>
          <button class="btn-ghost" @click="refresh">刷新</button>
        </div>
      </div>

      <PageState :loading="loading" :empty="!list.length"
                 empty-text="还没有结算账单，等核销产生后次日生成">
        <div class="ms-table-wrap">
          <table class="ms-table">
            <thead>
              <tr>
                <th>结算日</th>
                <th>核销笔数</th>
                <th>核销金额</th>
                <th>佣金</th>
                <th>应结金额</th>
                <th>状态</th>
                <th>打款时间</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="r in list" :key="r.periodDate">
                <td class="ms-day">{{ dayText(r.periodDate) }}</td>
                <td class="ms-num">{{ count(r.orderCount) }} 笔</td>
                <td class="ms-money">¥{{ money(r.grossAmount) }}</td>
                <td>
                  <div class="ms-commission">
                    <span>{{ percent(r.commissionRate) }}</span>
                    <span class="ms-dim">−¥{{ money(r.commissionAmount) }}</span>
                  </div>
                </td>
                <td><span class="ms-net">¥{{ money(r.netAmount) }}</span></td>
                <td>
                  <span class="status-pill" :class="STATUS[r.status]?.cls">
                    {{ STATUS[r.status]?.text || r.status }}
                  </span>
                </td>
                <td class="ms-time">{{ fmt(r.paidAt) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </PageState>

      <div v-if="total > 0" class="ms-pager">
        <el-pagination background layout="total, sizes, prev, pager, next"
                       :total="total" :current-page="page" :page-size="size"
                       :page-sizes="[10, 20, 50]"
                       @current-change="onPage" @size-change="onSize" />
      </div>
    </template>
  </MerchantShell>
</template>

<style scoped>
.ms-head { padding: 10px 0 0; }
.ms-title {
  margin: 14px 0 0;
  font-size: clamp(27px, 4vw, 38px);
  line-height: 1.2;
  letter-spacing: .04em;
}
.ms-sub {
  margin: 12px 0 0;
  max-width: 640px;
  font-size: 13px;
  line-height: 1.9;
  color: var(--text-2);
}
.ms-notice {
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
.ms-stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
  margin-top: 22px;
  transition: opacity .2s ease;
}
.ms-stats.is-loading { opacity: .6; }
.ms-stat { padding: 18px 20px; }
.ms-stat-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.ms-stat-label { font-size: 12px; letter-spacing: .1em; color: var(--text-2); }
.ms-stat-window { font-size: 10.5px; letter-spacing: .06em; color: var(--text-3); }
.ms-stat-amount {
  margin: 14px 0 0;
  font-family: var(--font-serif);
  font-size: clamp(22px, 3.2vw, 30px);
  line-height: 1.1;
  color: var(--gold-4);
}
.ms-stat-meta { margin: 8px 0 0; font-size: 12px; letter-spacing: .06em; color: var(--text-3); }
.ms-stat-meta b { margin-right: 2px; font-size: 15px; font-weight: 600; color: var(--text-1); }

/* ---------- 筛选与表格 ---------- */
.ms-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin: 30px 0 16px;
}
.ms-status { width: 150px; }
.ms-toolbar-actions { display: flex; align-items: center; gap: 10px; margin-left: auto; }

.ms-table-wrap {
  overflow-x: auto;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: linear-gradient(180deg, var(--ink-3), var(--ink-2));
}
.ms-table { width: 100%; min-width: 820px; border-collapse: collapse; }
.ms-table th {
  padding: 13px 16px;
  text-align: left;
  font-size: 10.5px;
  font-weight: 500;
  letter-spacing: .16em;
  color: var(--text-3);
  border-bottom: 1px solid var(--line);
  white-space: nowrap;
}
.ms-table td {
  padding: 15px 16px;
  vertical-align: middle;
  border-bottom: 1px solid rgba(255, 255, 255, .05);
  font-size: 13px;
}
.ms-table tr:last-child td { border-bottom: none; }
.ms-table tbody tr:hover { background: rgba(255, 255, 255, .018); }
.ms-day { white-space: nowrap; color: var(--text-1); }
.ms-num { white-space: nowrap; color: var(--text-2); }
.ms-money {
  font-family: var(--font-serif);
  font-size: 16px;
  color: var(--gold-4);
  white-space: nowrap;
}
.ms-commission { display: flex; flex-direction: column; gap: 3px; white-space: nowrap; }
.ms-dim { font-size: 11.5px; color: var(--text-3); }
.ms-net {
  font-family: var(--font-serif);
  font-size: 17px;
  color: var(--gold-4);
  white-space: nowrap;
}
.ms-time { font-size: 12px; color: var(--text-2); white-space: nowrap; }
.ms-pager { display: flex; justify-content: flex-end; margin-top: 16px; }

@media (max-width: 760px) {
  .ms-stats { grid-template-columns: 1fr; }
  .ms-toolbar { align-items: stretch; }
  .ms-status { width: 100%; }
  .ms-toolbar-actions { margin-left: 0; width: 100%; }
  .ms-toolbar-actions .btn-gold, .ms-toolbar-actions .btn-ghost { flex: 1; }
}
</style>
