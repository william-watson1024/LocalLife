<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi } from '../api'
import PageState from '../components/PageState.vue'

/**
 * 公告状态口径按 0/1/2 三态理解：0 草稿、1 已发布、2 已下线。
 * publishedAt 由后端在发布时写入，前端只展示。
 */
const STATUS = {
  0: { text: '草稿', cls: 'is-draft' },
  1: { text: '已发布', cls: 'is-on' },
  2: { text: '已下线', cls: 'is-off' }
}

const STATUS_OPTIONS = [
  { value: 0, label: '草稿' },
  { value: 1, label: '已发布' },
  { value: 2, label: '已下线' }
]

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const error = ref('')
const updatingId = ref(null)
let loadSeq = 0

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')
const fmtShort = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')
const statusText = (v) => STATUS[Number(v)]?.text || '—'
const statusCls = (v) => STATUS[Number(v)]?.cls || ''

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.announcements({ page: page.value, size: size.value })
    if (seq !== loadSeq) return
    list.value = Array.isArray(res?.records) ? res.records : []
    total.value = Number(res?.total || 0)
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '公告加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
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

/* ---------- 新增 / 编辑 ---------- */
const dialogVisible = ref(false)
const submitting = ref(false)
const editing = ref(null)
const formError = ref('')

function defaultForm() {
  return { title: '', content: '', status: 0 }
}

const form = reactive(defaultForm())
const dialogTitle = computed(() => (editing.value ? '编辑公告' : '新增公告'))

function openCreate() {
  editing.value = null
  Object.assign(form, defaultForm())
  formError.value = ''
  dialogVisible.value = true
}

function openEdit(row) {
  if (row?.id == null) return
  editing.value = row
  Object.assign(form, {
    title: row.title || '',
    content: row.content || '',
    status: [0, 1, 2].includes(Number(row.status)) ? Number(row.status) : 0
  })
  formError.value = ''
  dialogVisible.value = true
}

function validate() {
  const title = String(form.title || '').trim()
  if (!title) return '请输入公告标题'
  if (title.length > 64) return '公告标题不能超过 64 个字符'
  if (!String(form.content || '').trim()) return '请输入公告内容'
  if (String(form.content).length > 5000) return '公告内容不能超过 5000 个字符'
  if (![0, 1, 2].includes(Number(form.status))) return '请选择状态'
  return ''
}

async function submit() {
  if (submitting.value) return
  const message = validate()
  if (message) {
    formError.value = message
    return
  }

  const payload = {
    title: String(form.title).trim(),
    content: String(form.content).trim(),
    status: Number(form.status)
  }
  const isEdit = !!editing.value
  submitting.value = true
  formError.value = ''
  try {
    if (isEdit) {
      await adminApi.updateAnnouncement(editing.value.id, payload)
      ElMessage.success('公告已更新')
    } else {
      await adminApi.createAnnouncement(payload)
      ElMessage.success('公告已创建')
      page.value = 1
    }
    dialogVisible.value = false
    await load()
  } catch (e) {
    formError.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '保存失败，请稍后重试')
  } finally {
    submitting.value = false
  }
}

/* ---------- 发布 / 下线 ---------- */
async function changeStatus(row, target) {
  if (row?.id == null) return
  const action = target === 1 ? '发布' : '下线'
  try {
    await ElMessageBox.confirm(
      target === 1
        ? `发布后「${row.title}」会展示在用户端首页公告栏，发布时间由后端记录。确定发布？`
        : `下线后「${row.title}」将不再展示在用户端，之后可以重新发布。确定下线？`,
      action + '公告',
      { confirmButtonText: '确定' + action, cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  if (updatingId.value !== null) return
  updatingId.value = row.id
  try {
    await adminApi.updateAnnouncementStatus(row.id, target)
    ElMessage.success('已' + action)
    await load()
  } catch {
    // 可能已被其他管理员改动：刷新回真实状态
    await load()
  } finally {
    updatingId.value = null
  }
}

/* ---------- 详情 / 预览 ---------- */
const previewVisible = ref(false)
const previewItem = ref(null)

function openPreview(row) {
  if (row?.id == null) return
  previewItem.value = row
  previewVisible.value = true
}

function closePreview() {
  previewItem.value = null
}

// 窄屏把 5 列压成一条公告卡：标题 / 状态·发布时间 / 操作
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
        <h1 class="page-title">平台<span class="accent-text">公告</span></h1>
      </div>
      <button class="btn-primary page-head-action" @click="openCreate">新增公告</button>
    </header>

    <p v-if="error && list.length" class="error-bar">
      <span>{{ error }}（列表为上一次结果）</span>
      <button class="btn-text" @click="load">重试</button>
    </p>

    <div v-if="error && !list.length && !loading" class="announcements-error panel">
      <p class="announcements-error-title">公告加载失败</p>
      <p class="announcements-error-text">{{ error }}</p>
      <button class="btn-primary" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="还没有平台公告，新增一条开始">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="公告" min-width="0">
            <template #default="{ row }">
              <div class="announce-card">
                <div class="announce-card-head">
                  <span class="announce-card-title">{{ row.title }}</span>
                  <span class="status-pill" :class="statusCls(row.status)">
                    {{ statusText(row.status) }}
                  </span>
                </div>
                <p class="dim announce-card-meta">
                  发布时间 {{ fmtShort(row.publishedAt) }}
                </p>
                <div class="announce-card-actions">
                  <button class="btn-ghost btn-sm" @click="openPreview(row)">预览</button>
                  <button class="btn-ghost btn-sm" @click="openEdit(row)">编辑</button>
                  <button v-if="Number(row.status) !== 1" class="btn-ghost btn-sm"
                          :disabled="updatingId !== null" @click="changeStatus(row, 1)">发布</button>
                  <button v-else class="btn-ghost btn-sm is-danger"
                          :disabled="updatingId !== null" @click="changeStatus(row, 2)">下线</button>
                </div>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="标题" min-width="300">
            <template #default="{ row }">
              <div class="announcement-title">{{ row.title }}</div>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <span class="status-pill" :class="statusCls(row.status)">{{ statusText(row.status) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="发布时间" width="180">
            <template #default="{ row }"><span class="dim">{{ fmtShort(row.publishedAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="230" fixed="right">
            <template #default="{ row }">
              <button class="btn-ghost btn-sm" @click="openPreview(row)">预览</button>
              <button class="btn-ghost btn-sm" @click="openEdit(row)">编辑</button>
              <button v-if="Number(row.status) !== 1" class="btn-ghost btn-sm"
                      :disabled="updatingId !== null" @click="changeStatus(row, 1)">发布</button>
              <button v-else class="btn-ghost btn-sm is-danger"
                      :disabled="updatingId !== null" @click="changeStatus(row, 2)">下线</button>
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

    <!-- 新增 / 编辑公告 -->
    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="min(640px, 92vw)"
               :close-on-click-modal="false">
      <el-form class="announce-form" label-position="top" @submit.prevent="submit">
        <el-form-item label="公告标题">
          <el-input v-model="form.title" maxlength="64" show-word-limit
                    placeholder="例如：关于春节假期服务调整的公告" />
        </el-form-item>

        <el-form-item label="公告内容">
          <el-input v-model="form.content" type="textarea" :rows="9" maxlength="5000"
                    show-word-limit placeholder="支持多行文本，将原样展示给用户" />
        </el-form-item>

        <el-form-item label="状态">
          <el-select v-model="form.status" style="width:100%">
            <el-option v-for="s in STATUS_OPTIONS" :key="s.value"
                       :label="s.label" :value="s.value" />
          </el-select>
        </el-form-item>
      </el-form>

      <p v-if="formError" class="dialog-error">{{ formError }}</p>

      <template #footer>
        <div class="dialog-actions">
          <button class="btn-ghost" :disabled="submitting" @click="dialogVisible = false">取消</button>
          <button class="btn-primary" :disabled="submitting" @click="submit">
            {{ submitting ? '保存中…' : (editing ? '保存修改' : '创建公告') }}
          </button>
        </div>
      </template>
    </el-dialog>

    <!-- 预览：按用户端公告条展开后的阅读形态展示 -->
    <el-drawer v-model="previewVisible" title="公告预览" size="min(560px, 92vw)"
               @closed="closePreview">
      <div v-if="previewItem" class="preview-body">
        <div class="preview-head">
          <h2 class="preview-title">{{ previewItem.title }}</h2>
          <span class="status-pill" :class="statusCls(previewItem.status)">
            {{ statusText(previewItem.status) }}
          </span>
        </div>

        <p class="preview-meta">
          发布时间 {{ fmt(previewItem.publishedAt) }}
          <span class="dim"> · 创建于 {{ fmt(previewItem.createdAt) }}</span>
        </p>

        <p class="preview-content">{{ previewItem.content }}</p>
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
.page-head-action { margin-bottom: 4px; }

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
.table-wrap .btn-ghost + .btn-ghost { margin-left: 4px; }
.announcement-title {
  font-family: var(--font-display);
  font-size: 18px;
  font-weight: 700;
  line-height: 1.35;
  word-break: break-word;
}
/* 窄屏公告卡：标题·状态 / 发布时间 / 操作 */
.announce-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 4px 0;
}
.announce-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}
.announce-card-title {
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 700;
  line-height: 1.35;
  word-break: break-word;
}
.announce-card-meta {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  font-variant-numeric: tabular-nums;
}
.announce-card-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 2px;
}
.announce-card-actions .btn-ghost { padding: 5px 12px; font-size: 13px; }
/* 状态色三段：正常中性 / 异常黑底白字 / 需注意荧光绿 */
.status-pill.is-on {
  color: var(--ink);
  background: #fff;
  border-color: var(--ink);
}
.status-pill.is-off {
  color: #fff;
  background: var(--ink);
  border-color: var(--ink);
}
.status-pill.is-draft {
  color: var(--ink);
  background: var(--lime);
  border-color: var(--ink);
}
.btn-ghost.is-danger { color: var(--danger); border-color: var(--danger); }
.btn-ghost.is-danger:hover { color: #fff; background: var(--danger); }
.btn-ghost[disabled] { opacity: .35; cursor: not-allowed; }
.btn-ghost[disabled]:hover { background: transparent; color: var(--ink-mute); }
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
.announcements-error { padding: 48px 24px; text-align: center; }
.announcements-error-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 22px;
  letter-spacing: .02em;
}
.announcements-error-text { margin: 12px 0 24px; font-size: 14px; color: var(--ink-mute); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }
.announce-form :deep(.el-textarea__inner) {
  padding: 14px 16px;
  line-height: 1.9;
}
.dialog-error {
  margin: 14px 0 0;
  padding: 10px 14px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 14px;
  color: var(--danger);
}
.dialog-actions { display: flex; justify-content: flex-end; gap: 12px; }

/* ---------- 预览抽屉 ---------- */
.preview-body { min-height: 200px; }
.preview-head {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  flex-wrap: wrap;
}
.preview-title {
  margin: 0;
  font-size: 26px;
  line-height: 1.4;
  letter-spacing: .01em;
  word-break: break-word;
}
.preview-meta {
  margin: 12px 0 0;
  font-size: 13px;
  color: var(--ink-soft);
  font-variant-numeric: tabular-nums;
}
.preview-content {
  margin: 24px 0 0;
  padding: 20px;
  border: 2px solid var(--ink);
  background: var(--ink-3);
  font-size: 14px;
  line-height: 2;
  color: var(--ink);
  white-space: pre-wrap;
  word-break: break-word;
}

/* 窄屏下操作列不再吸边，否则固定列会盖住大半张表 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
}
@media (max-width: 640px) {
  .page-head { align-items: flex-start; }
  .page-head-action { width: 100%; }
}
</style>
