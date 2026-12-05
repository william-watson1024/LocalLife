<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'
import AdminTabs from '../components/AdminTabs.vue'

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 0, label: '待打款' },
  { value: 1, label: '已打款' }
]

const STATUS = {
  0: { text: '待打款', cls: 'status-10' },
  1: { text: '已打款', cls: 'status-20' }
}

const merchantId = ref('')
const merchantOptions = ref([])
const merchantLoading = ref(false)
const status = ref('')
const periodDate = ref('')
const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const payingId = ref(null)
let loadSeq = 0

const generateVisible = ref(false)
const generateDate = ref(yesterdayText())
const generating = ref(false)

const pad = (n) => String(n).padStart(2, '0')
function yesterdayText() {
  const d = new Date()
  d.setDate(d.getDate() - 1)
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

const money = (v) => Number(v || 0).toFixed(2)
const dayText = (v) => (v ? String(v).slice(0, 10) : '—')
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

function percent(v) {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v) * 100
  if (Number.isNaN(n)) return String(v)
  return n.toFixed(2).replace(/\.?0+$/, '') + '%'
}

function merchantText(row) {
  return row.merchantName || ('商家 #' + row.merchantId)
}

function currentParams() {
  return {
    merchantId: merchantId.value === '' || merchantId.value === null
      ? undefined
      : merchantId.value,
    status: status.value === '' ? undefined : status.value,
    date: periodDate.value || undefined,
    page: page.value,
    size: size.value
  }
}

/** 商家下拉：远程搜索，避免一次拉全量；账单筛选仍可直接用已选中的 id */
async function searchMerchants(keyword) {
  merchantLoading.value = true
  try {
    const res = await api.adminMerchants({ keyword: keyword || undefined, page: 1, size: 20 })
    merchantOptions.value = (res.records || []).map((m) => ({
      value: m.id,
      label: `${m.name}（#${m.id}）`
    }))
  } catch {
    // 下拉加载失败不影响列表；请求层已提示
  } finally {
    merchantLoading.value = false
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const res = await api.adminSettlements(currentParams())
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

function search() {
  page.value = 1
  load()
}

function reset() {
  merchantId.value = ''
  status.value = ''
  periodDate.value = ''
  page.value = 1
  load()
}

function refresh() {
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

/** 标记已打款：二次确认；状态筛选为待打款时最后一条被改走，回退一页避免越界 */
async function pay(row) {
  try {
    await ElMessageBox.confirm(
      `确认将「${merchantText(row)}」${dayText(row.periodDate)} 的账单`
        + `（应结 ¥${money(row.netAmount)}）标记为已打款？这里只记录状态，不会发起真实资金划转。`,
      '标记已打款',
      { confirmButtonText: '确认已打款', cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  if (payingId.value !== null) return
  payingId.value = row.id
  try {
    await api.paySettlement(row.id)
    ElMessage.success('已标记为已打款')
    await reloadAfterPay()
  } catch {
    // 可能已被别人标记：刷新一次，让页面回到真实状态
    await reloadAfterPay()
  } finally {
    payingId.value = null
  }
}

async function reloadAfterPay() {
  if (status.value === 0 && list.value.length === 1 && page.value > 1) page.value -= 1
  await load()
}

function openGenerate() {
  generateDate.value = yesterdayText()
  generateVisible.value = true
}

async function generate() {
  if (!generateDate.value || generating.value) return
  generating.value = true
  try {
    const res = await api.generateSettlements(generateDate.value)
    if (res.generated === 0 && res.skipped === 0) {
      ElMessage.info('当天没有已核销订单，未生成账单')
    } else if (res.generated === 0) {
      ElMessage.info(`没有新账单，跳过 ${res.skipped} 条已存在账单`)
    } else {
      ElMessage.success(`已生成 ${res.generated} 条，跳过 ${res.skipped} 条`)
    }
    generateVisible.value = false
    page.value = 1
    await load()
  } catch {
    // 请求层已经提示
  } finally {
    generating.value = false
  }
}

onMounted(() => {
  searchMerchants('')
  load()
})
</script>

<template>
  <div class="page">
    <section class="head">
      <p class="eyebrow">Admin</p>
      <h1 class="hero-title" style="font-size:clamp(28px,4vw,42px);margin-top:14px">
        平台<span class="gold-text">结算</span>
      </h1>
      <p class="hero-sub">
        按核销日归集的商家结算账单；这里只记录账单与打款状态，不做真实分账或资金划转。
      </p>
    </section>

    <AdminTabs />

    <div class="filters panel">
      <el-select v-model="merchantId" class="f-merchant" filterable remote clearable
                 :remote-method="searchMerchants" :loading="merchantLoading"
                 placeholder="全部商家">
        <el-option v-for="m in merchantOptions" :key="m.value"
                   :label="m.label" :value="m.value" />
      </el-select>

      <el-select v-model="status" class="f-status" placeholder="全部状态">
        <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>

      <el-date-picker v-model="periodDate" class="f-date" type="date"
                      value-format="YYYY-MM-DD" placeholder="结算日" clearable />

      <div class="filter-actions">
        <button class="btn-ghost" @click="openGenerate">补生成账单</button>
        <button class="btn-gold" @click="search">查询</button>
        <button class="btn-ghost" @click="reset">重置</button>
        <button class="btn-ghost" @click="refresh">刷新</button>
      </div>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有符合条件的结算账单">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="ID" prop="id" width="80" />

          <el-table-column label="商家" min-width="180">
            <template #default="{ row }">
              <div class="merchant-name">{{ merchantText(row) }}</div>
              <div class="dim">#{{ row.merchantId }}</div>
            </template>
          </el-table-column>

          <el-table-column label="结算日" width="110">
            <template #default="{ row }">{{ dayText(row.periodDate) }}</template>
          </el-table-column>

          <el-table-column label="核销笔数" width="100">
            <template #default="{ row }">{{ row.orderCount }} 笔</template>
          </el-table-column>

          <el-table-column label="核销金额" width="110">
            <template #default="{ row }"><span class="amount">¥{{ money(row.grossAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="佣金" min-width="130">
            <template #default="{ row }">
              <div>{{ percent(row.commissionRate) }}</div>
              <div class="dim">−¥{{ money(row.commissionAmount) }}</div>
            </template>
          </el-table-column>

          <el-table-column label="应结金额" width="110">
            <template #default="{ row }"><span class="amount">¥{{ money(row.netAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <span class="status-pill" :class="STATUS[row.status]?.cls">
                {{ STATUS[row.status]?.text || row.status }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="打款时间" width="170">
            <template #default="{ row }"><span class="dim">{{ fmt(row.paidAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="130" fixed="right">
            <template #default="{ row }">
              <button v-if="row.status === 0" class="btn-ghost btn-sm"
                      :disabled="payingId !== null" @click="pay(row)">标记已打款</button>
              <span v-else class="dim">已打款</span>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </PageState>

    <div v-if="total > 0" class="pager">
      <el-pagination background layout="total, sizes, prev, pager, next"
                     :total="total" :current-page="page" :page-size="size"
                     :page-sizes="[10, 20, 50]"
                     @current-change="onPage" @size-change="onSize" />
    </div>

    <el-dialog v-model="generateVisible" title="补生成结算账单" width="min(420px, 92vw)">
      <p class="gen-tip">
        按所选日期的已核销订单归集生成账单；已存在（含已打款）的账单会跳过，不会覆盖。
      </p>
      <el-date-picker v-model="generateDate" type="date" value-format="YYYY-MM-DD"
                      placeholder="选择结算日" style="width:100%" />
      <template #footer>
        <div class="gen-actions">
          <button class="btn-ghost" :disabled="generating" @click="generateVisible = false">取消</button>
          <button class="btn-gold" :disabled="!generateDate || generating" @click="generate">
            {{ generating ? '生成中…' : '开始生成' }}
          </button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.head { padding: 10px 0 22px; }
.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  padding: 14px 16px;
  margin-bottom: 18px;
}
.f-merchant { flex: 0 0 240px; width: 240px; }
.f-status { flex: 0 0 140px; width: 140px; }
.f-date { flex: 0 0 170px; width: 170px; }
.filter-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-left: auto;
  flex: 0 0 auto;
  flex-wrap: wrap;
}
.table-wrap { overflow: hidden; }
.table-wrap .btn-ghost { white-space: nowrap; }
.merchant-name {
  font-family: var(--font-serif);
  font-size: 15px;
  letter-spacing: .02em;
}
.amount { font-family: var(--font-serif); color: var(--gold-4); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }
.gen-tip {
  margin: 0 0 16px;
  font-size: 12px;
  line-height: 1.8;
  color: var(--text-2);
}
.gen-actions { display: flex; justify-content: flex-end; gap: 10px; }
.gen-actions .btn-ghost[disabled] { opacity: .4; cursor: not-allowed; }
@media (max-width: 760px) {
  .f-merchant, .f-status, .f-date { flex: 1 1 100%; width: 100%; }
  .filter-actions { flex: 1 1 100%; margin-left: 0; width: 100%; }
  .filter-actions .btn-gold, .filter-actions .btn-ghost { flex: 1; }
}
</style>
