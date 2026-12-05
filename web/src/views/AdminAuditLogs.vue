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
    <section class="head">
      <p class="eyebrow">Admin</p>
      <h1 class="hero-title" style="font-size:clamp(28px,4vw,42px);margin-top:14px">
        操作<span class="gold-text">审计</span>
      </h1>
      <p class="hero-sub">
        管理端写操作与后台接口的只读审计记录；按管理员、路径、结果和日期定位请求，点「详情」查看完整 query。
      </p>
    </section>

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
        <button class="btn-gold" @click="search">查询</button>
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
      <button class="btn-gold" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="没有符合条件的审计日志">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="时间" width="170">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="管理员" min-width="150">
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

          <el-table-column label="路径" min-width="220">
            <template #default="{ row }">
              <span class="path-cell mono" :title="row.path || ''">{{ row.path || '—' }}</span>
            </template>
          </el-table-column>

          <el-table-column label="状态码" width="90">
            <template #default="{ row }">
              <span class="code" :class="statusCodeClass(row.statusCode)">
                {{ row.statusCode == null || row.statusCode === '' ? '—' : row.statusCode }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="结果" width="90">
            <template #default="{ row }">
              <span class="result-pill" :class="'is-' + successState(row.success)">
                {{ successText(row.success) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="IP" width="130">
            <template #default="{ row }">
              <span class="mono ip">{{ row.ip || '—' }}</span>
            </template>
          </el-table-column>

          <el-table-column label="错误信息" min-width="200">
            <template #default="{ row }">
              <span class="err-cell" :class="{ 'is-empty': !row.errorMessage }"
                    :title="row.errorMessage || ''">
                {{ row.errorMessage || '—' }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="90" fixed="right">
            <template #default="{ row }">
              <button class="btn-text" @click="openDetail(row)">详情</button>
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

    <el-drawer v-model="detailDrawer" title="审计日志详情" size="min(560px, 94vw)">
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
          <h3>请求参数 query</h3>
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
.head { padding: 10px 0 22px; }
.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  padding: 14px 16px;
  margin-bottom: 18px;
}
.f-admin { flex: 0 0 130px; width: 130px; }
.f-path { flex: 0 0 240px; width: 240px; }
.f-result { flex: 0 0 130px; width: 130px; }
.f-date { flex: 0 0 260px; width: 260px; min-width: 0; }
.f-date :deep(.el-date-editor) { width: 100%; }
.filter-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-left: auto;
  flex: 0 0 auto;
  flex-wrap: wrap;
}
.table-wrap { overflow: hidden; }
.mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--text-2);
  white-space: nowrap;
}
.admin-name {
  font-family: var(--font-serif);
  font-size: 13.5px;
  letter-spacing: .02em;
}
.method {
  display: inline-block;
  min-width: 46px;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 11px;
  letter-spacing: .04em;
  color: var(--text-2);
}
.method-get { color: var(--gold-4); }
.method-post, .method-patch, .method-put, .method-delete { color: #d98a8a; }
.path-cell {
  display: block;
  max-width: 340px;
  overflow: hidden;
  text-overflow: ellipsis;
}
.code { font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace; font-size: 12px; }
.code-ok { color: var(--ok); }
.code-warn { color: var(--gold-4); }
.code-bad { color: var(--danger); }
.result-pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 11.5px;
  letter-spacing: .04em;
  border: 1px solid var(--line-2);
}
.result-pill.is-ok {
  color: var(--ok);
  background: rgba(127, 174, 106, .1);
  border-color: rgba(127, 174, 106, .3);
}
.result-pill.is-fail {
  color: var(--danger);
  background: rgba(217, 83, 79, .1);
  border-color: rgba(217, 83, 79, .3);
}
.result-pill.is-unknown {
  color: var(--text-3);
  background: rgba(255, 255, 255, .03);
  border-color: rgba(255, 255, 255, .08);
}
.ip { font-size: 11.5px; }
.err-cell {
  display: block;
  max-width: 320px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: #d98a8a;
}
.err-cell.is-empty { color: var(--text-3); }
.error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 0 14px;
  padding: 10px 16px;
  border: 1px solid rgba(217, 83, 79, .32);
  border-radius: var(--r-sm);
  background: rgba(217, 83, 79, .07);
  font-size: 12px;
  color: #e6a5a3;
}
.audit-error { padding: 44px 28px; text-align: center; }
.audit-error-title {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 20px;
  letter-spacing: .06em;
}
.audit-error-text { margin: 10px 0 20px; font-size: 12.5px; color: var(--text-3); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* ---------- 详情抽屉 ---------- */
.audit-detail { min-height: 180px; }
.break { white-space: normal; word-break: break-all; }
.detail-block { margin-top: 20px; }
.detail-block h3 {
  margin: 0 0 10px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .12em;
  color: var(--text-2);
}
.detail-block pre {
  margin: 0;
  padding: 12px 14px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: rgba(255, 255, 255, .02);
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 11.5px;
  line-height: 1.8;
  color: var(--text-2);
  white-space: pre-wrap;
  word-break: break-all;
}
.detail-block pre.is-error {
  color: #e6a5a3;
  border-color: rgba(217, 83, 79, .28);
  background: rgba(217, 83, 79, .06);
}

@media (max-width: 900px) {
  .f-admin, .f-path, .f-result, .f-date { flex: 1 1 100%; width: 100%; }
  .filter-actions { flex: 1 1 100%; margin-left: 0; width: 100%; }
  .filter-actions .btn-gold, .filter-actions .btn-ghost { flex: 1; }
}
</style>
