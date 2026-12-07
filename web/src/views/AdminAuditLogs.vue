<script setup>
import { onMounted, ref } from 'vue'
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

onMounted(load)
</script>

<template>
  <div class="page">
    <header class="page-head">
      <p class="eyebrow">操作审计</p>
      <h1 class="page-title">操作<span class="accent-text">审计</span></h1>
      <p class="page-sub">
        管理端写操作与后台接口的只读审计记录。按管理员、路径、结果和日期定位请求，点「详情」查看完整请求参数。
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
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="时间" width="160">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="管理员" min-width="130">
            <template #default="{ row }">
              <div class="admin-name">{{ adminLabel(row) }}</div>
              <div v-if="row.adminName && row.adminId != null" class="dim">#{{ row.adminId }}</div>
            </template>
          </el-table-column>

          <el-table-column label="方法" width="80">
            <template #default="{ row }">
              <span class="method" :class="methodClass(row.method)">{{ row.method || '—' }}</span>
            </template>
          </el-table-column>

          <el-table-column label="路径" min-width="200">
            <template #default="{ row }">
              <span class="path-cell mono" :title="row.path || ''">{{ row.path || '—' }}</span>
            </template>
          </el-table-column>

          <el-table-column label="状态码" width="80">
            <template #default="{ row }">
              <span class="code" :class="statusCodeClass(row.statusCode)">
                {{ row.statusCode == null || row.statusCode === '' ? '—' : row.statusCode }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="结果" width="80">
            <template #default="{ row }">
              <span class="result-pill" :class="'is-' + successState(row.success)">
                {{ successText(row.success) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="IP" width="110">
            <template #default="{ row }">
              <span class="mono ip">{{ row.ip || '—' }}</span>
            </template>
          </el-table-column>

          <el-table-column label="错误信息" min-width="180">
            <template #default="{ row }">
              <span class="err-cell" :class="{ 'is-empty': !row.errorMessage }"
                    :title="row.errorMessage || ''">
                {{ row.errorMessage || '—' }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="100" fixed="right">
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

        <section class="detail-block">
          <h3>错误信息</h3>
          <pre :class="{ 'is-error': !!detailRow.errorMessage }">{{ detailRow.errorMessage || '—' }}</pre>
        </section>
      </div>
    </el-drawer>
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
.page-sub {
  margin: 12px 0 0;
  max-width: 880px;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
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
.path-cell {
  display: block;
  max-width: 340px;
  overflow: hidden;
  text-overflow: ellipsis;
}
.code {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.code-ok { color: var(--ok); }
.code-warn { color: var(--ink); }
.code-bad { color: var(--danger); }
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
.result-pill.is-ok {
  color: var(--ink);
  background: var(--lime);
}
.result-pill.is-fail {
  color: var(--danger);
  background: #fff;
  border-color: var(--danger);
}
.result-pill.is-unknown {
  color: var(--ink-mute);
  background: var(--ink-4);
  border-color: var(--line-2);
}
.ip { font-size: 12px; }
.err-cell {
  display: block;
  max-width: 320px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--danger);
}
.err-cell.is-empty { color: var(--ink-mute); }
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
