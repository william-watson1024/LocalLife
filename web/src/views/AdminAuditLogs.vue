<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { adminApi } from '../api'
import PageState from '../components/PageState.vue'

const SUCCESS_OPTIONS = [
  { value: '', label: '全部结果' },
  { value: 1, label: '成功' },
  { value: 0, label: '失败' }
]

// 输入框和「已应用」条件分开：翻页/刷新始终使用最近一次点「查询」的条件
const adminIdInput = ref('')
const pathInput = ref('')
const success = ref('')
const range = ref([])

const applied = ref({ adminId: '', path: '', success: '', from: '', to: '' })

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const error = ref('')
let loadSeq = 0

const detailDrawer = ref(false)
const detailRow = ref(null)

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

function currentParams() {
  const a = applied.value
  return {
    adminId: a.adminId || undefined,
    path: a.path || undefined,
    success: a.success === '' ? undefined : a.success,
    from: a.from || undefined,
    to: a.to || undefined,
    page: page.value,
    size: size.value
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.auditLogs(currentParams())
    if (seq !== loadSeq) return
    list.value = Array.isArray(res?.records) ? res.records : []
    total.value = Number(res?.total || 0)
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '审计日志加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function search() {
  const idText = String(adminIdInput.value || '').trim()
  if (idText && (!/^\d+$/.test(idText) || Number(idText) <= 0)) {
    ElMessage.warning('管理员 ID 需为正整数')
    return
  }
  const r = Array.isArray(range.value) ? range.value : []
  applied.value = {
    adminId: idText,
    path: String(pathInput.value || '').trim(),
    success: success.value,
    from: r[0] || '',
    to: r[1] || ''
  }
  page.value = 1
  load()
}

function reset() {
  adminIdInput.value = ''
  pathInput.value = ''
  success.value = ''
  range.value = []
  applied.value = { adminId: '', path: '', success: '', from: '', to: '' }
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

function adminLabel(row) {
  if (row?.adminName) return row.adminName
  return row?.adminId != null ? '管理员 #' + row.adminId : '—'
}

function successState(v) {
  if (v === true || v === 1 || v === '1') return 'ok'
  if (v === false || v === 0 || v === '0') return 'fail'
  return 'unknown'
}

function successText(v) {
  const state = successState(v)
  if (state === 'ok') return '成功'
  if (state === 'fail') return '失败'
  return '—'
}

function methodClass(method) {
  return 'method-' + String(method || '').toLowerCase()
}

function statusCodeClass(code) {
  const n = Number(code)
  if (!Number.isFinite(n)) return ''
  if (n >= 500) return 'code-bad'
  if (n >= 400) return 'code-warn'
  if (n >= 200 && n < 400) return 'code-ok'
  return ''
}

function openDetail(row) {
  detailRow.value = row
  detailDrawer.value = true
}

/** query 正常是字符串；后端若直接序列化对象，详情里按 JSON 展开，避免显示 [object Object] */
function queryText(query) {
  if (query === null || query === undefined || query === '') return '—'
  if (typeof query === 'string') return query
  try {
    return JSON.stringify(query, null, 2)
  } catch {
    return String(query)
  }
}

// 窄屏把 5 列压成一条审计卡：结果·时间 / 请求 / 管理员 / 错误 / 详情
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
  load()
})

onBeforeUnmount(() => {
  narrowQuery?.removeEventListener('change', syncNarrow)
})
</script>

<template>
  <div class="page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-title">操作<span class="accent-text">审计</span></h1>
      </div>
      <p v-if="total" class="page-count" aria-label="记录总数">
        <strong>{{ total }}</strong><span>条记录</span>
      </p>
    </header>

    <div class="filters panel">
      <el-input v-model="adminIdInput" class="f-admin" placeholder="管理员 ID"
                clearable @keyup.enter="search" />

      <el-input v-model="pathInput" class="f-path" placeholder="路径关键词，如 /api/admin/users"
                clearable @keyup.enter="search" />

      <el-select v-model="success" class="f-result" placeholder="全部结果">
        <el-option v-for="s in SUCCESS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>

      <div class="f-date">
        <el-date-picker v-model="range" type="daterange" unlink-panels
                        value-format="YYYY-MM-DD"
                        range-separator="至" start-placeholder="开始日期"
                        end-placeholder="结束日期" />
      </div>

      <div class="filter-actions">
        <button class="btn-primary" @click="search">查询</button>
        <button class="btn-ghost" @click="reset">重置</button>
        <button class="btn-ghost" @click="refresh">刷新</button>
      </div>
    </div>

    <p v-if="error && list.length" class="error-bar">
      <span>{{ error }}（列表为上一次结果）</span>
      <button class="btn-text" @click="load">重试</button>
    </p>

    <div v-if="error && !list.length && !loading" class="audit-error panel">
      <p class="audit-error-title">审计日志加载失败</p>
      <p class="audit-error-text">{{ error }}</p>
      <button class="btn-primary" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="没有符合条件的审计日志">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="审计记录" min-width="0">
            <template #default="{ row }">
              <div class="audit-card">
                <div class="audit-card-head">
                  <span class="result-pill" :class="'is-' + successState(row.success)">
                    {{ successText(row.success) }}
                  </span>
                  <span class="code" :class="statusCodeClass(row.statusCode)">
                    {{ row.statusCode == null || row.statusCode === '' ? '—' : row.statusCode }}
                  </span>
                  <span class="dim audit-card-time">{{ fmt(row.createdAt) }}</span>
                </div>
                <div class="audit-card-req">
                  <span class="method" :class="methodClass(row.method)">{{ row.method || '—' }}</span>
                  <span class="mono audit-card-path">{{ row.path || '—' }}</span>
                </div>
                <p class="dim audit-card-meta">
                  {{ adminLabel(row) }}<span v-if="row.adminName && row.adminId != null"> · #{{ row.adminId }}</span>
                </p>
                <div v-if="row.errorMessage" class="err-line">{{ row.errorMessage }}</div>
                <div class="audit-card-actions">
                  <button class="btn-ghost btn-sm" @click="openDetail(row)">详情</button>
                </div>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="时间" width="160">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="管理员" min-width="150">
            <template #default="{ row }">
              <div class="admin-name">{{ adminLabel(row) }}</div>
              <div v-if="row.adminName && row.adminId != null" class="dim">#{{ row.adminId }}</div>
            </template>
          </el-table-column>

          <el-table-column label="请求" min-width="300">
            <template #default="{ row }">
              <div class="request-cell">
                <span class="method" :class="methodClass(row.method)">{{ row.method || '—' }}</span>
                <span class="path-cell mono" :title="row.path || ''">{{ row.path || '—' }}</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="结果" min-width="230">
            <template #default="{ row }">
              <div class="result-cell">
                <span class="result-pill" :class="'is-' + successState(row.success)">
                  {{ successText(row.success) }}
                </span>
                <span class="code" :class="statusCodeClass(row.statusCode)">
                  {{ row.statusCode == null || row.statusCode === '' ? '—' : row.statusCode }}
                </span>
              </div>
              <div v-if="row.errorMessage" class="err-line" :title="row.errorMessage">
                {{ row.errorMessage }}
              </div>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="88" fixed="right">
            <template #default="{ row }">
              <button class="btn-ghost btn-sm" @click="openDetail(row)">详情</button>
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

    <el-drawer v-model="detailDrawer" title="审计日志详情" size="min(560px, 92vw)">
      <div v-if="detailRow" class="audit-detail">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="时间">{{ fmt(detailRow.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="管理员">
            {{ adminLabel(detailRow) }}
            <span v-if="detailRow.adminName && detailRow.adminId != null" class="dim">
              · #{{ detailRow.adminId }}
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="方法">{{ detailRow.method || '—' }}</el-descriptions-item>
          <el-descriptions-item label="路径">
            <span class="mono break">{{ detailRow.path || '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="状态码">
            <span class="code" :class="statusCodeClass(detailRow.statusCode)">
              {{ detailRow.statusCode == null || detailRow.statusCode === '' ? '—' : detailRow.statusCode }}
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="结果">
            <span class="result-pill" :class="'is-' + successState(detailRow.success)">
              {{ successText(detailRow.success) }}
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="IP">{{ detailRow.ip || '—' }}</el-descriptions-item>
        </el-descriptions>

        <section class="detail-block">
          <h3>请求参数</h3>
          <pre>{{ queryText(detailRow.query) }}</pre>
        </section>

        <section v-if="detailRow.errorMessage" class="detail-block">
          <h3>错误信息</h3>
          <pre class="is-error">{{ detailRow.errorMessage }}</pre>
        </section>
      </div>
    </el-drawer>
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
.page-count {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 0;
  padding-left: 20px;
  border-left: 2px solid var(--ink);
  white-space: nowrap;
}
.page-count strong {
  font-family: var(--font-sans);
  font-size: 32px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.03em;
  font-variant-numeric: tabular-nums;
}
.page-count span { font-size: 13px; color: var(--ink-mute); }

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
.f-admin { flex: 0 0 130px; width: 130px; }
.f-path { flex: 1 1 200px; max-width: 280px; }
.f-result { flex: 0 0 130px; width: 130px; }
.f-date { flex: 0 0 250px; width: 250px; min-width: 0; }
.f-date :deep(.el-date-editor) { width: 100%; }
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
  padding: 3px 10px;
  font-size: 14px;
  white-space: nowrap;
}
.mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--ink-soft);
  white-space: nowrap;
}
.admin-name {
  font-family: var(--font-display);
  font-size: 15px;
  font-weight: 700;
  line-height: 1.4;
}
.method {
  display: inline-block;
  min-width: 52px;
  padding: 2px 6px;
  border: 1.5px solid var(--line-2);
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: .04em;
  text-align: center;
  color: var(--ink-mute);
}
.method-get { color: var(--ink-mute); border-color: var(--line); }
.method-post,
.method-patch,
.method-put,
.method-delete { color: var(--lime); background: var(--ink); border-color: var(--ink); }
.request-cell {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.path-cell {
  display: block;
  flex: 1 1 auto;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
}
.code {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.code-ok { color: var(--ink-soft); }
.code-warn { color: var(--ink); }
.code-bad { color: var(--danger); }
.result-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}
.result-pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .02em;
  border: 1.5px solid var(--ink);
  white-space: nowrap;
}
/* 状态色三段：正常中性 / 异常黑底白字 / 需注意荧光绿 */
.result-pill.is-ok {
  color: var(--ink);
  background: #fff;
  border-color: var(--ink);
}
.result-pill.is-fail {
  color: #fff;
  background: var(--ink);
  border-color: var(--ink);
}
.result-pill.is-unknown {
  color: var(--ink-mute);
  background: var(--ink-4);
  border-color: var(--line-2);
}
.err-line {
  display: block;
  margin-top: 3px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  color: var(--danger);
}
/* 窄屏审计卡：结果·状态码·时间 / 请求 / 管理员 / 错误 / 详情 */
.audit-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 4px 0;
}
.audit-card-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.audit-card-time {
  margin-left: auto;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}
.audit-card-req {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.audit-card-path {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
}
.audit-card-meta {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
}
.audit-card-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 2px;
}
.audit-card-actions .btn-ghost { padding: 5px 12px; font-size: 13px; }
.error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 0 16px;
  padding: 10px 16px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 14px;
  color: var(--danger);
}
.audit-error { padding: 48px 24px; text-align: center; }
.audit-error-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 22px;
  letter-spacing: .02em;
}
.audit-error-text { margin: 12px 0 24px; font-size: 14px; color: var(--ink-mute); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* ---------- 详情抽屉 ---------- */
.audit-detail { min-height: 180px; }
.break { white-space: normal; word-break: break-all; }
.detail-block { margin-top: 24px; }
.detail-block h3 {
  margin: 0 0 10px;
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 700;
  letter-spacing: .01em;
  color: var(--ink);
}
.detail-block pre {
  margin: 0;
  padding: 12px 14px;
  border: 1.5px solid var(--line-2);
  background: var(--ink-3);
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  line-height: 1.8;
  color: var(--ink-soft);
  white-space: pre-wrap;
  word-break: break-all;
}
.detail-block pre.is-error {
  color: var(--danger);
  border-color: var(--danger);
  background: #fff;
}

/* 窄屏下操作列不再吸边，否则固定列会盖住大半张表 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
  .page-head { align-items: flex-start; gap: 16px; }
  .page-count { padding-left: 0; border-left: 0; }
  .f-admin,
  .f-path,
  .f-result,
  .f-date { flex: 1 1 100%; width: 100%; max-width: none; }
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
