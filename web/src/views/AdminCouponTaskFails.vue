<script setup>
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, adminApi } from '../api'
import PageState from '../components/PageState.vue'

const router = useRouter()

const STATUS_OPTIONS = [
  { value: '', label: '全部失败' },
  { value: 5, label: '失败' },
  { value: 4, label: '部分成功' },
  { value: 2, label: '已中断' }
]
const defaultTime = [new Date(2000, 0, 1, 0, 0, 0), new Date(2000, 0, 1, 23, 59, 59)]

const filter = reactive({ merchantId: '', status: '', keyword: '', range: [] })
const applied = ref({ merchantId: '', status: '', keyword: '', from: '', to: '' })
const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const stats = ref({ failedTasks: 0, merchants: 0, last24h: 0 })

const merchants = ref([])
const merchantLoading = ref(false)
let merchantSeq = 0
let loadSeq = 0

function currentParams() {
  const a = applied.value
  return {
    failed: 1,
    merchantId: a.merchantId || undefined,
    status: a.status === '' ? undefined : a.status,
    keyword: a.keyword || undefined,
    from: a.from || undefined,
    to: a.to || undefined,
    page: page.value,
    size: size.value
  }
}

function statsParams() {
  const a = applied.value
  return {
    merchantId: a.merchantId || undefined,
    keyword: a.keyword || undefined,
    from: a.from || undefined,
    to: a.to || undefined
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const res = await api.adminCouponTasks(currentParams())
    if (seq !== loadSeq) return
    list.value = res.records
    total.value = res.total
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function loadStats() {
  try {
    stats.value = await api.adminCouponTaskStats(statsParams())
  } catch { /* 已提示 */ }
}

function search() {
  const range = Array.isArray(filter.range) ? filter.range : []
  applied.value = {
    merchantId: filter.merchantId || '',
    status: filter.status === undefined || filter.status === null ? '' : filter.status,
    keyword: (filter.keyword || '').trim(),
    from: range[0] || '',
    to: range[1] || ''
  }
  page.value = 1
  load()
  loadStats()
}

function reset() {
  filter.merchantId = ''
  filter.status = ''
  filter.keyword = ''
  filter.range = []
  search()
}

function refresh() {
  load()
  loadStats()
}

async function searchMerchants(query) {
  const seq = ++merchantSeq
  merchantLoading.value = true
  try {
    // 管理端没有 C 端 token，商家下拉必须走管理端接口
    const res = await adminApi.adminMerchants({ keyword: query || '', page: 1, size: 20 })
    if (seq !== merchantSeq) return
    merchants.value = res.records
  } catch { /* 已提示 */ } finally {
    if (seq === merchantSeq) merchantLoading.value = false
  }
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

function goDetail(taskId) {
  router.push('/admin/coupon-task-fails/' + taskId)
}

function statusText(status) {
  return { 2: '已中断', 4: '部分成功', 5: '失败' }[status] || '未知'
}

function reasonText(task) {
  if (task.errorMessage) return task.errorMessage
  return task.status === 4 ? '部分用户失败' : '—'
}

function fmt(value) {
  return value ? String(value).replace('T', ' ').slice(0, 16) : '—'
}

// 窄屏把 7 列压成一条失败任务卡：任务·状态 / 任务号·券·商家 / 人数 / 原因·时间 / 详情
const narrow = ref(false)
let narrowQuery = null
function syncNarrow(event) {
  narrow.value = event.matches
}

onMounted(() => {
  if (typeof window !== 'undefined' && window.matchMedia) {
    narrowQuery = window.matchMedia('(max-width: 820px)')
    narrow.value = narrowQuery.matches
    narrowQuery.addEventListener('change', syncNarrow)
  }
  searchMerchants('')
  load()
  loadStats()
})

onBeforeUnmount(() => {
  narrowQuery?.removeEventListener('change', syncNarrow)
})
</script>

<template>
  <div class="page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-title">发券<span class="accent-text">失败</span></h1>
      </div>
      <div class="page-stat">
        <p class="page-stat-main">
          <strong>{{ stats.failedTasks }}</strong><span>个失败任务</span>
        </p>
        <p class="page-stat-sub">涉及商家 {{ stats.merchants }} · 近 24 小时 {{ stats.last24h }}</p>
      </div>
    </header>

    <div class="filters panel">
      <el-select v-model="filter.merchantId" filterable remote clearable
                 class="f-merchant" placeholder="全部商家"
                 :remote-method="searchMerchants" :loading="merchantLoading">
        <el-option v-for="m in merchants" :key="m.id" :label="m.name" :value="m.id" />
      </el-select>

      <el-select v-model="filter.status" class="f-status" placeholder="全部失败">
        <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)" :label="s.label" :value="s.value" />
      </el-select>

      <div class="f-date">
        <el-date-picker v-model="filter.range" type="daterange" unlink-panels
                        value-format="YYYY-MM-DD HH:mm:ss" :default-time="defaultTime"
                        range-separator="至" start-placeholder="失败开始"
                        end-placeholder="失败结束" />
      </div>

      <el-input v-model="filter.keyword" class="f-keyword" placeholder="任务号 / 任务名"
                clearable @keyup.enter="search" />

      <div class="filter-actions">
        <button class="btn-primary" @click="search">查询</button>
        <button class="btn-ghost" @click="reset">重置</button>
        <button class="btn-ghost" @click="refresh">刷新</button>
      </div>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有符合条件的失败任务">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="失败任务" min-width="0">
            <template #default="{ row }">
              <div class="fail-card">
                <div class="fail-card-head">
                  <span class="fail-card-title">{{ row.task.title }}</span>
                  <span class="pill" :class="'pill-' + row.task.status">{{ statusText(row.task.status) }}</span>
                </div>
                <p class="dim fail-card-meta">
                  {{ row.task.taskNo }} · {{ row.templateTitle }} · {{ row.merchantName }}
                </p>
                <p class="fail-card-counts">
                  失败 {{ row.task.failedCount }} / 名单 {{ row.task.totalCount }}
                  <span class="dim">· 成功 {{ row.task.successCount }}</span>
                </p>
                <p class="dim fail-card-meta">
                  待处理 {{ row.openFailCount }} · 格式错 {{ row.task.invalidRows }}
                  · {{ fmt(row.task.finishedAt || row.task.updatedAt) }}
                </p>
                <div v-if="reasonText(row.task) !== '—'" class="fail-card-reason">{{ reasonText(row.task) }}</div>
                <div class="fail-card-actions">
                  <button class="btn-ghost btn-sm" @click="goDetail(row.taskId)">详情</button>
                </div>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="任务 / 券" min-width="230">
            <template #default="{ row }">
              <div class="task-name">{{ row.task.title }}</div>
              <div class="dim task-meta">{{ row.task.taskNo }} · {{ row.templateTitle }}</div>
            </template>
          </el-table-column>

          <el-table-column label="商家" min-width="130">
            <template #default="{ row }"><span class="dim">{{ row.merchantName }}</span></template>
          </el-table-column>

          <el-table-column label="人数" min-width="240">
            <template #default="{ row }">
              <div>名单 {{ row.task.totalCount }} · 成功 {{ row.task.successCount }} · 失败 {{ row.task.failedCount }}</div>
              <div class="dim">待处理 {{ row.openFailCount }} · 格式错 {{ row.task.invalidRows }}</div>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <span class="pill" :class="'pill-' + row.task.status">{{ statusText(row.task.status) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="失败原因" min-width="170">
            <template #default="{ row }">
              <span class="dim reason">{{ reasonText(row.task) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="失败时间" width="150">
            <template #default="{ row }">
              <span class="dim">{{ fmt(row.task.finishedAt || row.task.updatedAt) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="100" fixed="right">
            <template #default="{ row }">
              <button class="btn-ghost btn-sm" @click="goDetail(row.taskId)">详情</button>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </PageState>

    <div v-if="total > 0" class="pager">
      <el-pagination background layout="total, sizes, prev, pager, next"
                     :total="total" :current-page="page" :page-size="size"
                     :page-sizes="[10, 20, 50, 100]"
                     @current-change="onPage" @size-change="onSize" />
    </div>
  </div>
</template>

<style scoped>
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
  flex-wrap: wrap;
  padding: 8px 0 24px;
  margin-bottom: 24px;
  border-bottom: 2px solid var(--ink);
}
.page-head-main { min-width: 0; flex: 1 1 420px; }
.page-title {
  margin: 0;
  font-size: clamp(30px, 4.2vw, 44px);
  line-height: 1.1;
  letter-spacing: -.01em;
}
.page-stat { text-align: right; }
.page-stat-main {
  display: flex;
  align-items: baseline;
  justify-content: flex-end;
  gap: 8px;
  margin: 0;
  white-space: nowrap;
}
.page-stat-main strong {
  font-family: var(--font-sans);
  font-size: 32px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.03em;
  font-variant-numeric: tabular-nums;
}
.page-stat-main span { font-size: 13px; color: var(--ink-mute); }
.page-stat-sub {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--ink-mute);
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}

.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: stretch;
  gap: 12px;
  padding: 16px;
  margin-bottom: 20px;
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
.f-merchant { flex: 0 0 170px; width: 170px; }
.f-status { flex: 0 0 130px; width: 130px; }
.f-date { flex: 0 0 280px; width: 280px; min-width: 0; }
.f-date :deep(.el-date-editor) { width: 100%; }
.f-keyword { flex: 1 1 160px; max-width: 220px; }
.filter-actions {
  display: flex;
  align-items: stretch;
  gap: 8px;
  margin-left: auto;
  flex-wrap: wrap;
}
.filter-actions .btn-primary,
.filter-actions .btn-ghost { height: 40px; padding: 0 20px; }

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
  padding: 4px 12px;
  font-size: 14px;
  white-space: nowrap;
}
.task-name {
  margin-bottom: 4px;
  font-family: var(--font-display);
  font-size: 16px;
  font-weight: 700;
  line-height: 1.4;
}
.task-meta {
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
}
.reason {
  display: block;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
}
.pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border: 1.5px solid var(--ink);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .02em;
  white-space: nowrap;
}
/* 状态色三段：正常中性 / 异常黑底白字 / 需注意荧光绿 */
.pill-2 {
  color: var(--ink);
  background: var(--lime);
  border-color: var(--ink);
}
.pill-4 {
  color: var(--ink);
  background: var(--lime);
  border-color: var(--ink);
}
.pill-5 {
  color: #fff;
  background: var(--ink);
  border-color: var(--ink);
}
/* 窄屏失败任务卡：任务·状态 / 任务号·券·商家 / 人数 / 待处理·时间 / 原因 / 详情 */
.fail-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 4px 0;
}
.fail-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}
.fail-card-title {
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 700;
  line-height: 1.35;
  word-break: break-word;
}
.fail-card-meta {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  font-variant-numeric: tabular-nums;
  word-break: break-all;
}
.fail-card-counts {
  margin: 0;
  font-size: 14px;
  font-weight: 700;
  line-height: 1.5;
  font-variant-numeric: tabular-nums;
}
.fail-card-counts .dim { font-weight: 400; }
.fail-card-reason {
  font-size: 13px;
  line-height: 1.6;
  color: var(--danger);
}
.fail-card-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 2px;
}
.fail-card-actions .btn-ghost { padding: 5px 12px; font-size: 13px; }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* 窄屏下操作列不再吸边，否则固定列会盖住大半张表 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
  .page-head { align-items: flex-start; gap: 16px; }
  .page-stat { text-align: left; }
  .page-stat-main { justify-content: flex-start; }
  .f-merchant,
  .f-status { flex: 1 1 calc(50% - 6px); width: calc(50% - 6px); max-width: none; }
  .f-date,
  .f-keyword { flex: 1 1 100%; width: 100%; max-width: none; }
  .filter-actions {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    margin-left: 0;
    width: 100%;
  }
  .filter-actions .btn-primary,
  .filter-actions .btn-ghost { width: 100%; padding: 0 8px; }
}
</style>
