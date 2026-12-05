<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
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
        ? `发布后「${row.title}」会展示在 C 端公告栏，发布时间由后端记录。确定发布？`
        : `下线后「${row.title}」将不再展示在 C 端，之后可以重新发布。确定下线？`,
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

onMounted(load)
</script>

<template>
  <div class="page">
    <section class="head">
      <div class="head-copy">
        <p class="eyebrow">Admin</p>
        <h1 class="hero-title" style="font-size:clamp(28px,4vw,42px);margin-top:14px">
          平台<span class="gold-text">公告</span>
        </h1>
        <p class="hero-sub">
          发布面向 C 端用户的平台公告；发布后展示在首页公告栏，下线后立即撤下。
          支持先存草稿，确认内容后再发布。
        </p>
      </div>
      <button class="btn-gold create-btn" @click="openCreate">新增公告</button>
    </section>

    <p v-if="error && list.length" class="error-bar">
      <span>{{ error }}（列表为上一次结果）</span>
      <button class="btn-text" @click="load">重试</button>
    </p>

    <div v-if="error && !list.length && !loading" class="announcements-error panel">
      <p class="announcements-error-title">公告加载失败</p>
      <p class="announcements-error-text">{{ error }}</p>
      <button class="btn-gold" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="还没有平台公告，新增一条开始">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="标题" min-width="260">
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
            <template #default="{ row }"><span class="dim">{{ fmt(row.publishedAt) }}</span></template>
          </el-table-column>

          <el-table-column label="创建时间" width="180">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="210" fixed="right">
            <template #default="{ row }">
              <button class="btn-text" @click="openPreview(row)">预览</button>
              <button class="btn-text" @click="openEdit(row)">编辑</button>
              <button v-if="Number(row.status) !== 1" class="btn-text"
                      :disabled="updatingId !== null" @click="changeStatus(row, 1)">发布</button>
              <button v-else class="btn-text danger"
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
    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="min(640px, 94vw)"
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

        <p class="form-tip">
          草稿不会展示；选择「已发布」保存后由后端写入发布时间，并立即展示在 C 端首页公告栏。
        </p>
      </el-form>

      <p v-if="formError" class="dialog-error">{{ formError }}</p>

      <template #footer>
        <div class="dialog-actions">
          <button class="btn-ghost" :disabled="submitting" @click="dialogVisible = false">取消</button>
          <button class="btn-gold" :disabled="submitting" @click="submit">
            {{ submitting ? '保存中…' : (editing ? '保存修改' : '创建公告') }}
          </button>
        </div>
      </template>
    </el-dialog>

    <!-- 预览：按 C 端公告条展开后的阅读形态展示 -->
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

        <p class="form-tip">
          这是公告在 C 端首页点开后的阅读形态；只有「已发布」的公告会真正展示。
        </p>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 18px;
  flex-wrap: wrap;
  padding: 10px 0 22px;
}
.head-copy { min-width: 0; }
.create-btn { margin-bottom: 4px; }
.table-wrap { overflow-x: auto; }
.announcement-title {
  font-family: var(--font-serif);
  font-size: 15px;
  letter-spacing: .02em;
  word-break: break-all;
}
.status-pill.is-on {
  color: var(--ok);
  background: rgba(127, 174, 106, .1);
  border-color: rgba(127, 174, 106, .3);
}
.status-pill.is-off {
  color: var(--text-3);
  background: rgba(255, 255, 255, .03);
  border-color: rgba(255, 255, 255, .08);
}
.status-pill.is-draft {
  color: var(--gold-4);
  background: rgba(217, 182, 78, .08);
  border-color: rgba(217, 182, 78, .35);
}
.btn-text.danger:hover { color: var(--danger); }
.btn-text[disabled] { opacity: .35; cursor: not-allowed; }
.btn-text[disabled]:hover { color: var(--text-3); }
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
.announcements-error { padding: 44px 28px; text-align: center; }
.announcements-error-title {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 20px;
  letter-spacing: .06em;
}
.announcements-error-text { margin: 10px 0 20px; font-size: 12.5px; color: var(--text-3); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }
.announce-form :deep(.el-textarea__inner) {
  border-radius: var(--r-md);
  padding: 14px 16px;
  line-height: 1.9;
}
.form-tip {
  margin: 4px 0 0;
  font-size: 11.5px;
  line-height: 1.8;
  color: var(--text-3);
}
.dialog-error {
  margin: 14px 0 0;
  padding: 9px 12px;
  border: 1px solid rgba(217, 83, 79, .32);
  border-radius: var(--r-sm);
  background: rgba(217, 83, 79, .07);
  font-size: 12px;
  color: #e6a5a3;
}
.dialog-actions { display: flex; justify-content: flex-end; gap: 10px; }

.preview-body { min-height: 200px; }
.preview-head {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  flex-wrap: wrap;
}
.preview-title {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 24px;
  line-height: 1.4;
  letter-spacing: .03em;
  word-break: break-word;
}
.preview-meta {
  margin: 12px 0 0;
  font-size: 12px;
  color: var(--text-2);
}
.preview-content {
  margin: 22px 0 0;
  padding: 18px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: rgba(255, 255, 255, .015);
  font-size: 13.5px;
  line-height: 2;
  color: var(--text-1);
  white-space: pre-wrap;
  word-break: break-word;
}

@media (max-width: 640px) {
  .head { align-items: flex-start; }
  .create-btn { width: 100%; }
}
</style>
