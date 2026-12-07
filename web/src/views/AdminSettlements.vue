<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api, adminApi } from '../api'
import PageState from '../components/PageState.vue'

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 0, label: '待打款' },
  { value: 1, label: '已打款' }
]

// 状态色阶统一走共享 .status-pill：status-10 荧光绿＝需要处理，
// status-30 灰字＝已结束。
const STATUS = {
  0: { text: '待打款', cls: 'status-10' },
  1: { text: '已打款', cls: 'status-30' }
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
const selectedRows = ref([])
const batchPaying = ref(false)
const exporting = ref(false)
const exportError = ref('')
let loadSeq = 0
let exportTimer = null
let exportSeq = 0

/** 窄屏（390/1024 不触发）换成账单卡列表，与 AdminOrders 的 narrow 分支同法 */
const narrow = ref(false)
let narrowQuery = null
function syncNarrow(e) { narrow.value = e.matches }

/** 导出任务轮询：每 1.5 秒一次，最多 60 次（约 90 秒）后按超时处理 */
const EXPORT_POLL_INTERVAL = 1500
const EXPORT_POLL_LIMIT = 60

const pad = (n) => String(n).padStart(2, '0')
function yesterdayText() {
  const d = new Date()
  d.setDate(d.getDate() - 1)
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
}

const generateVisible = ref(false)
const generateDate = ref(yesterdayText())
const generating = ref(false)

const money = (v) => Number(v || 0).toFixed(2)
const dayText = (v) => (v ? String(v).slice(0, 10) : '—')
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')
/** 状态格里的打款时间只留「月-日 时:分」，完整时间放 title */
const paidShort = (t) => (t ? String(t).replace('T', ' ').slice(5, 16) : '')

const selectedTotal = computed(() => selectedRows.value.reduce(
  (sum, row) => sum + Number(row.netAmount || 0),
  0
))

/** 本页合计：只汇总当前页，不冒充筛选结果全量（接口不返回聚合） */
const pageTotal = computed(() => list.value.reduce(
  (sum, row) => sum + Number(row.netAmount || 0),
  0
))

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
  selectedRows.value = []
  await load()
}

/** 导出参数不带分页：导出的是当前筛选下的全部账单 */
function exportParams() {
  return {
    merchantId: merchantId.value === '' || merchantId.value === null
      ? undefined
      : merchantId.value,
    status: status.value === '' ? undefined : status.value,
    date: periodDate.value || undefined
  }
}

function downloadName() {
  const parts = ['平台结算']
  if (periodDate.value) parts.push(periodDate.value)
  if (status.value !== '') parts.push(status.value === 0 ? '待打款' : '已打款')
  if (merchantId.value !== '' && merchantId.value !== null) parts.push('商家' + merchantId.value)
  const d = new Date()
  parts.push(`${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}`)
  return parts.join('-') + '.xlsx'
}

function stopExportPolling() {
  if (exportTimer) clearTimeout(exportTimer)
  exportTimer = null
}

/** 触发浏览器下载；文件名优先用后端 Content-Disposition，其次任务里的 fileName */
function saveExportFile(blob, filename) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  a.click()
  URL.revokeObjectURL(url)
}

/** 导出收尾：失败时保留行内原因和「重试」入口，同时给一次全局提示 */
function failExport(message, seq) {
  if (seq !== exportSeq) return
  exporting.value = false
  exportError.value = message
  ElMessage.warning(message)
}

async function downloadExport(task, seq) {
  try {
    const res = await adminApi.downloadSettlementExport(task.taskNo)
    if (seq !== exportSeq) return
    if (!res?.blob) throw new Error('导出内容为空')
    saveExportFile(res.blob, res.filename || task.fileName || downloadName())
    exporting.value = false
    exportError.value = ''
    const rowCount = Number(task.rowCount || 0)
    ElMessage.success(rowCount > 0
      ? `导出完成（${rowCount} 条），已开始下载`
      : '导出完成，已开始下载')
  } catch (e) {
    if (seq !== exportSeq) return
    exporting.value = false
    if (e?.unauthorized) return
    failExport(e?.message || '下载导出文件失败，请重试', seq)
  }
}

function scheduleExportPoll(taskNo, seq, polled) {
  if (seq !== exportSeq) return
  exportTimer = setTimeout(() => { pollExportTask(taskNo, seq, polled) }, EXPORT_POLL_INTERVAL)
}

/**
 * 轮询导出任务：0 待处理 / 1 处理中继续等，2 完成自动下载，3 失败展示 error。
 * 单次查询失败不立刻放弃：任务通常仍在生成，在剩余次数内继续轮询。
 */
async function pollExportTask(taskNo, seq, polled) {
  exportTimer = null
  if (seq !== exportSeq) return
  if (polled >= EXPORT_POLL_LIMIT) {
    failExport('导出超时，请稍后重试', seq)
    return
  }

  let task
  try {
    task = await adminApi.settlementExportTask(taskNo)
  } catch (e) {
    if (seq !== exportSeq) return
    if (e?.unauthorized) {
      exporting.value = false
      return
    }
    if (polled + 1 >= EXPORT_POLL_LIMIT) {
      failExport('导出超时，请稍后重试', seq)
      return
    }
    scheduleExportPoll(taskNo, seq, polled + 1)
    return
  }
  if (seq !== exportSeq) return

  if (!task) {
    failExport('导出任务状态异常，请重试', seq)
    return
  }
  if (Number(task.status) === 2) {
    await downloadExport(task, seq)
    return
  }
  if (Number(task.status) === 3) {
    failExport(task.error || '导出失败，请稍后重试', seq)
    return
  }
  if (polled + 1 >= EXPORT_POLL_LIMIT) {
    failExport('导出超时，请稍后重试', seq)
    return
  }
  scheduleExportPoll(taskNo, seq, polled + 1)
}

/**
 * 导出 xlsx：按当前筛选创建异步任务 → 轮询状态 → 完成后自动下载。
 * 轮询期间 exporting 保持 true，按钮禁用，避免重复创建任务。
 */
async function exportList() {
  if (exporting.value) return
  exportSeq += 1
  const seq = exportSeq
  stopExportPolling()
  exportError.value = ''
  exporting.value = true

  let task
  try {
    task = await adminApi.createSettlementExportTask(exportParams())
  } catch (e) {
    if (seq !== exportSeq) return
    exporting.value = false
    // 请求层已提示；这里只保留行内原因，方便直接点「重试」
    if (!e?.unauthorized) exportError.value = e?.message || '创建导出任务失败，请重试'
    return
  }
  if (seq !== exportSeq) return
  if (!task?.taskNo) {
    failExport('创建导出任务失败，请重试', seq)
    return
  }

  // 进度由工具条上的行内状态展示，不再额外弹 toast，避免同一句话出现两次
  if (Number(task.status) === 2) {
    await downloadExport(task, seq)
    return
  }
  if (Number(task.status) === 3) {
    failExport(task.error || '导出失败，请稍后重试', seq)
    return
  }
  scheduleExportPoll(task.taskNo, seq, 0)
}

function onSelectionChange(rows) {
  selectedRows.value = Array.isArray(rows) ? rows : []
}

const canSelect = (row) => row?.status === 0

/** 批量打款：只勾选待打款账单，二次确认后调用 pay-batch 并展示 paid/skipped */
async function payBatch() {
  if (batchPaying.value) return
  const rows = selectedRows.value.filter((row) => row.status === 0)
  if (!rows.length) {
    ElMessage.warning('请先勾选待打款的结算账单')
    return
  }
  const ids = rows.map((row) => row.id).filter((id) => id !== null && id !== undefined)
  if (!ids.length) {
    ElMessage.warning('选中的账单缺少有效 ID')
    return
  }
  const total = rows.reduce((sum, row) => sum + Number(row.netAmount || 0), 0)
  try {
    await ElMessageBox.confirm(
      `确认将选中的 ${ids.length} 条待打款账单（合计应结 ¥${money(total)}）标记为已打款？`
        + '这里只记录打款状态，不会发起真实资金划转。',
      '批量打款',
      { confirmButtonText: '确认打款', cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  batchPaying.value = true
  try {
    const res = await adminApi.paySettlementsBatch(ids)
    const paid = Number(res?.paid || 0)
    const skipped = Number(res?.skipped || 0)
    if (paid > 0 && skipped > 0) {
      ElMessage.success(`已标记 ${paid} 条已打款，跳过 ${skipped} 条`)
    } else if (paid > 0) {
      ElMessage.success(`已标记 ${paid} 条已打款`)
    } else {
      ElMessage.info(`没有账单被打款，跳过 ${skipped} 条（可能已被其他管理员处理）`)
    }
    selectedRows.value = []
    await reloadAfterBatch()
  } catch {
    // 可能已被别人打款：清空选择并刷新，让页面回到真实状态
    selectedRows.value = []
    await reloadAfterBatch()
  } finally {
    batchPaying.value = false
  }
}

async function reloadAfterBatch() {
  await load()
  // 批量打款后当前页可能整体越界，回退到最后一个有数据的页
  const maxPage = Math.max(1, Math.ceil(total.value / size.value))
  if (page.value > maxPage) {
    page.value = maxPage
    await load()
  }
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
  if (typeof window !== 'undefined' && window.matchMedia) {
    narrowQuery = window.matchMedia('(max-width: 820px)')
    narrow.value = narrowQuery.matches
    narrowQuery.addEventListener('change', syncNarrow)
  }
  searchMerchants('')
  load()
})

onUnmounted(() => {
  narrowQuery?.removeEventListener('change', syncNarrow)
  // 组件卸载：停掉轮询，并让在途请求的回调失效，避免卸载后继续提示/下载
  exportSeq += 1
  stopExportPolling()
})
</script>

<template>
  <div class="page">
    <header class="page-head">
      <p class="eyebrow">结算账单<template v-if="total"> · {{ total }} 笔</template></p>
      <h1 class="page-title">平台<span class="accent-text">结算</span></h1>
    </header>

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

      <div class="f-date">
        <el-date-picker v-model="periodDate" type="date" style="width:100%"
                        value-format="YYYY-MM-DD" placeholder="结算日" clearable />
      </div>

      <div class="filter-actions">
        <button class="btn-primary" @click="search">查询</button>
        <button class="btn-ghost" @click="reset">重置</button>
      </div>
    </div>

    <!-- 结果集工具条：本页合计 + 导出/补生成/刷新/批量打款，与筛选区分成两级 -->
    <div class="list-toolbar">
      <p class="list-summary">
        <template v-if="list.length">本页合计 <strong>¥{{ money(pageTotal) }}</strong></template>
        <template v-if="selectedRows.length">
          <span v-if="list.length" class="summary-sep">·</span>
          已选 <strong>{{ selectedRows.length }}</strong> 条 · 应结 ¥{{ money(selectedTotal) }}
        </template>
      </p>

      <div class="toolbar-actions">
        <span v-if="exporting" class="export-status" role="status" aria-live="polite">
          <span class="export-spinner" aria-hidden="true"></span>
          导出任务已创建，正在生成…
        </span>
        <span v-else-if="exportError" class="export-status export-status-error" role="alert">
          <span class="export-error-text" :title="exportError">{{ exportError }}</span>
          <button type="button" class="export-retry" @click="exportList">重试</button>
        </span>
        <button class="btn-ghost" :disabled="exporting" @click="exportList">
          {{ exporting ? '导出中…' : '导出' }}
        </button>
        <button class="btn-ghost" @click="openGenerate">补生成账单</button>
        <button class="btn-ghost" @click="refresh">刷新</button>
        <button class="btn-primary"
                :disabled="!selectedRows.length || batchPaying || payingId !== null"
                @click="payBatch">
          {{ batchPaying ? '批量打款中…' : '批量打款' + (selectedRows.length ? `（${selectedRows.length}）` : '') }}
        </button>
      </div>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有符合条件的结算账单">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" row-key="id" style="width:100%" :show-header="false"
                  @selection-change="onSelectionChange">
          <el-table-column type="selection" width="42" :selectable="canSelect" />

          <el-table-column label="账单" min-width="0">
            <template #default="{ row }">
              <div class="ledger">
                <div class="ledger-head">
                  <span class="ledger-merchant">{{ merchantText(row) }}</span>
                  <span class="status-pill" :class="STATUS[row.status]?.cls">
                    {{ STATUS[row.status]?.text || row.status }}
                  </span>
                </div>
                <p class="ledger-net">¥{{ money(row.netAmount) }}</p>
                <p class="ledger-meta">
                  核销 {{ row.orderCount }} 笔 · ¥{{ money(row.grossAmount) }}
                  · 佣金 {{ percent(row.commissionRate) }}（−¥{{ money(row.commissionAmount) }}）
                </p>
                <p class="ledger-meta">
                  {{ dayText(row.periodDate) }}<template v-if="row.paidAt"> · 打款 {{ paidShort(row.paidAt) }}</template>
                </p>
                <div v-if="row.status === 0" class="ledger-actions">
                  <button class="btn-ghost btn-sm" :disabled="payingId !== null || batchPaying"
                          @click="pay(row)">标记已打款</button>
                </div>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" row-key="id" style="width:100%"
                  @selection-change="onSelectionChange">
          <el-table-column type="selection" width="46" :selectable="canSelect" />

          <el-table-column label="商家" min-width="150">
            <template #default="{ row }">
              <div class="merchant-name">{{ merchantText(row) }}</div>
            </template>
          </el-table-column>

          <el-table-column label="结算日" width="96">
            <template #default="{ row }">{{ dayText(row.periodDate) }}</template>
          </el-table-column>

          <el-table-column label="核销笔数" width="86" align="right">
            <template #default="{ row }">{{ row.orderCount }} 笔</template>
          </el-table-column>

          <el-table-column label="核销金额" width="100" align="right">
            <template #default="{ row }"><span class="amount-gross">¥{{ money(row.grossAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="佣金" min-width="96" align="right">
            <template #default="{ row }">
              <div>{{ percent(row.commissionRate) }}</div>
              <div class="dim">−¥{{ money(row.commissionAmount) }}</div>
            </template>
          </el-table-column>

          <el-table-column label="应结金额" width="100" align="right">
            <template #default="{ row }"><span class="amount-net">¥{{ money(row.netAmount) }}</span></template>
          </el-table-column>

          <!-- 打款时间并进状态格：单独一列会把 1024 档的表格撑出横向滚动 -->
          <el-table-column label="状态" width="112">
            <template #default="{ row }">
              <div class="status-cell">
                <span class="status-pill" :class="STATUS[row.status]?.cls">
                  {{ STATUS[row.status]?.text || row.status }}
                </span>
                <span v-if="row.paidAt" class="paid-date" :title="fmt(row.paidAt)">
                  {{ paidShort(row.paidAt) }}
                </span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="124" fixed="right">
            <template #default="{ row }">
              <button v-if="row.status === 0" class="btn-ghost btn-sm"
                      :disabled="payingId !== null || batchPaying" @click="pay(row)">标记已打款</button>
              <span v-else class="dim">—</span>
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
      <p class="gen-tip">已存在的账单（含已打款）会跳过，不会覆盖。</p>
      <el-date-picker v-model="generateDate" type="date" value-format="YYYY-MM-DD"
                      placeholder="选择结算日" style="width:100%" />
      <template #footer>
        <div class="gen-actions">
          <button class="btn-ghost" :disabled="generating" @click="generateVisible = false">取消</button>
          <button class="btn-primary" :disabled="!generateDate || generating" @click="generate">
            {{ generating ? '生成中…' : '开始生成' }}
          </button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-head {
  padding: 8px 0 24px;
  margin-bottom: 24px;
  border-bottom: 2px solid var(--ink);
}
.page-title {
  margin: 12px 0 0;
  font-size: clamp(30px, 3.6vw, 42px);
  line-height: 1.12;
  letter-spacing: -.01em;
}

.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: stretch;
  gap: 12px;
  padding: 16px;
  margin-bottom: 16px;
}
.filters :deep(.el-input__wrapper),
.filters :deep(.el-select__wrapper) {
  min-height: 40px;
  border-radius: 0;
  background: #fff !important;
  box-shadow: inset 0 0 0 2px var(--ink) !important;
}
.filters :deep(.el-input__wrapper.is-focus),
.filters :deep(.el-select__wrapper.is-focused) {
  box-shadow: inset 0 0 0 2px var(--ink), 0 0 0 3px var(--lime) !important;
}
.f-merchant { flex: 0 0 240px; width: 240px; }
.f-status { flex: 0 0 148px; width: 148px; }
.f-date { flex: 0 0 172px; width: 172px; }
.filter-actions {
  display: flex;
  align-items: stretch;
  gap: 8px;
  margin-left: auto;
  flex: 0 0 auto;
  flex-wrap: wrap;
}
.filter-actions .btn-primary,
.filter-actions .btn-ghost { height: 40px; padding: 0 16px; }

.export-status {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  max-width: 100%;
  font-size: 13px;
  color: var(--ink-mute);
}
.export-status-error { color: var(--danger); }
.export-error-text {
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.export-retry {
  flex: 0 0 auto;
  padding: 0;
  border: 0;
  background: none;
  font: inherit;
  font-weight: 700;
  color: var(--ink);
  text-decoration: underline;
  text-underline-offset: 3px;
  cursor: pointer;
}
.export-retry:hover { background: var(--lime); }
/* 画成方块而不是圆环：页面里除胶囊外不留圆角 */
.export-spinner {
  flex: 0 0 auto;
  width: 10px;
  height: 10px;
  border: 2px solid var(--ink);
  border-top-color: var(--lime);
  animation: export-spin .8s linear infinite;
}
@keyframes export-spin { to { transform: rotate(360deg); } }

.table-wrap { overflow: hidden; }
.table-wrap :deep(.el-table) {
  font-size: 14px;
  font-variant-numeric: tabular-nums;
}
.table-wrap :deep(th.el-table__cell) {
  font-size: 13px;
  letter-spacing: .02em;
}
.table-wrap :deep(.el-table__header-wrapper th.el-table__cell) {
  border-bottom: 2px solid var(--ink);
}
.table-wrap .btn-ghost {
  padding: 4px 10px;
  font-size: 14px;
  white-space: nowrap;
}
/* 结果集工具条：左「本页合计」，右「导出 / 补生成 / 刷新 / 批量打款」 */
.list-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.list-summary {
  margin: 0 auto 0 0;
  font-size: 13px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.list-summary strong {
  font-size: 16px;
  font-weight: 800;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.summary-sep { margin: 0 6px; }
.toolbar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.toolbar-actions .btn-primary,
.toolbar-actions .btn-ghost { height: 40px; padding: 0 16px; }
.filter-actions .btn-ghost[disabled],
.toolbar-actions .btn-ghost[disabled],
.toolbar-actions .btn-primary[disabled] { opacity: .35; cursor: not-allowed; }

/* 窄屏账单卡：商家 / 应结 / 核销明细 / 日期压成一列 */
.ledger { display: flex; flex-direction: column; gap: 4px; padding: 4px 0; }
.ledger-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.ledger-merchant {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: var(--font-display);
  font-size: 15px;
  font-weight: 700;
}
.ledger-net {
  margin: 2px 0 0;
  font-size: 20px;
  font-weight: 800;
  line-height: 1.2;
  letter-spacing: -.01em;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.ledger-meta {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-3);
  font-variant-numeric: tabular-nums;
}
.ledger-actions { display: flex; justify-content: flex-end; margin-top: 8px; }
.merchant-name {
  font-family: var(--font-display);
  font-size: 15px;
  font-weight: 700;
}
.status-cell { display: flex; flex-direction: column; gap: 4px; align-items: flex-start; }
.paid-date {
  font-size: 13px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
/* 金额分级：应结为主（16/800），核销为次（灰字），和商户端 .ms-net / .ms-money 一致 */
.amount-net {
  font-size: 16px;
  font-weight: 800;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.amount-gross {
  font-weight: 600;
  color: var(--text-2);
  font-variant-numeric: tabular-nums;
}
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }
.gen-tip {
  margin: 0 0 16px;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-soft);
}
.gen-actions { display: flex; justify-content: flex-end; gap: 8px; }
.gen-actions .btn-ghost[disabled],
.gen-actions .btn-primary[disabled] { opacity: .35; cursor: not-allowed; }

@media (max-width: 760px) {
  .f-merchant, .f-status, .f-date { flex: 1 1 100%; width: 100%; }
  .filter-actions {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 8px;
    margin-left: 0;
    width: 100%;
  }
  .filter-actions .btn-primary,
  .filter-actions .btn-ghost { width: 100%; padding: 0 8px; }
  .list-toolbar { flex-direction: column; align-items: stretch; gap: 8px; }
  .list-summary { margin: 0; }
  .toolbar-actions {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 8px;
  }
  .toolbar-actions .btn-primary,
  .toolbar-actions .btn-ghost { width: 100%; padding: 0 8px; }
  .toolbar-actions .btn-primary { grid-column: 1 / -1; }
  .toolbar-actions .export-status { grid-column: 1 / -1; }
}
/* 窄屏下操作列不再吸边：固定列会盖住大半屏，商家名被截断 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
}
</style>
