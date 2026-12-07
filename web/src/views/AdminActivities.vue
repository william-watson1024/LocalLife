<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi } from '../api'
import PageState from '../components/PageState.vue'

/**
 * 活动状态口径按 0/1/2 三态理解：0 草稿、1 已上线、2 已下线。
 * C 端只展示「已上线」且处于时间范围内的活动，最终过滤以后端为准。
 */
const STATUS = {
  0: { text: '草稿', cls: 'is-draft' },
  1: { text: '已上线', cls: 'is-on' },
  2: { text: '已下线', cls: 'is-off' }
}

const STATUS_OPTIONS = [
  { value: 0, label: '草稿' },
  { value: 1, label: '已上线' },
  { value: 2, label: '已下线' }
]

const TYPE = {
  BANNER: '横幅',
  ACTIVITY: '活动位'
}

const TYPE_OPTIONS = [
  { value: 'BANNER', label: '横幅（首页大图）' },
  { value: 'ACTIVITY', label: '活动位（首页活动入口）' }
]

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const error = ref('')
const updatingId = ref(null)
let loadSeq = 0

const fmtShort = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')
const statusText = (v) => STATUS[Number(v)]?.text || '—'
const statusCls = (v) => STATUS[Number(v)]?.cls || ''
const typeText = (v) => TYPE[v] || v || '—'

function pad(n) {
  return String(n).padStart(2, '0')
}

function localDateTime(date) {
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
    + `T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

/** 列表时间是 ISO 字符串，转成 date-picker 的 value-format 格式 */
function toDateTimeValue(v) {
  if (!v) return ''
  return String(v).replace(' ', 'T').slice(0, 19)
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.activities({ page: page.value, size: size.value })
    if (seq !== loadSeq) return
    list.value = Array.isArray(res?.records) ? res.records : []
    total.value = Number(res?.total || 0)
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '活动加载失败')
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
const imageError = ref(false)

function defaultForm() {
  return {
    title: '',
    subtitle: '',
    imageUrl: '',
    linkUrl: '',
    type: 'BANNER',
    sortNo: 0,
    status: 0,
    startAt: localDateTime(new Date()),
    endAt: localDateTime(new Date(Date.now() + 7 * 86400_000))
  }
}

const form = reactive(defaultForm())
const dialogTitle = computed(() => (editing.value ? '编辑活动' : '新增活动'))

watch(() => form.imageUrl, () => { imageError.value = false })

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
    subtitle: row.subtitle || '',
    imageUrl: row.imageUrl || '',
    linkUrl: row.linkUrl || '',
    type: row.type === 'ACTIVITY' ? 'ACTIVITY' : 'BANNER',
    sortNo: Number(row.sortNo) || 0,
    status: [0, 1, 2].includes(Number(row.status)) ? Number(row.status) : 0,
    startAt: toDateTimeValue(row.startAt),
    endAt: toDateTimeValue(row.endAt)
  })
  formError.value = ''
  dialogVisible.value = true
}

function validate() {
  const title = String(form.title || '').trim()
  if (!title) return '请输入活动标题'
  if (title.length > 64) return '活动标题不能超过 64 个字符'
  if (String(form.subtitle || '').length > 128) return '副标题不能超过 128 个字符'
  if (!['BANNER', 'ACTIVITY'].includes(form.type)) return '请选择活动类型'
  if (!Number.isInteger(Number(form.sortNo)) || Number(form.sortNo) < 0) {
    return '排序值必须是大于等于 0 的整数'
  }
  if (!form.startAt) return '请选择开始时间'
  if (!form.endAt) return '请选择结束时间'
  if (new Date(form.endAt) <= new Date(form.startAt)) return '结束时间必须晚于开始时间'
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
    subtitle: String(form.subtitle || '').trim() || null,
    imageUrl: String(form.imageUrl || '').trim() || null,
    linkUrl: String(form.linkUrl || '').trim() || null,
    type: form.type,
    sortNo: Number(form.sortNo),
    status: Number(form.status),
    startAt: form.startAt,
    endAt: form.endAt
  }
  const isEdit = !!editing.value
  submitting.value = true
  formError.value = ''
  try {
    if (isEdit) {
      await adminApi.updateActivity(editing.value.id, payload)
      ElMessage.success('活动已更新')
    } else {
      await adminApi.createActivity(payload)
      ElMessage.success('活动已创建')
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

/* ---------- 上线 / 下线 / 草稿 ---------- */
async function changeStatus(row, target) {
  if (row?.id == null) return
  const action = target === 1 ? '上线' : (target === 0 ? '转为草稿' : '下线')
  const tip = target === 1
    ? `上线后「${row.title}」会按时间范围展示在用户端。确定上线？`
    : target === 0
      ? `转为草稿后「${row.title}」不会在用户端展示，之后可以继续编辑再上线。确定转为草稿？`
      : `下线后「${row.title}」会立即从用户端撤下，之后可以重新上线。确定下线？`
  try {
    await ElMessageBox.confirm(tip, action + '活动', {
      confirmButtonText: '确定' + action,
      cancelButtonText: '再想想',
      type: 'warning'
    })
  } catch { return }

  if (updatingId.value !== null) return
  updatingId.value = row.id
  try {
    await adminApi.updateActivityStatus(row.id, target)
    ElMessage.success('已' + action)
    await load()
  } catch {
    // 可能已被其他管理员改动：刷新回真实状态
    await load()
  } finally {
    updatingId.value = null
  }
}

// 窄屏把 7 列压成一条活动卡：标题·类型 / 副标题 / 排序·展示时间·状态 / 操作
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
        <h1 class="page-title">平台<span class="accent-text">活动</span></h1>
      </div>
      <button class="btn-primary page-head-action" @click="openCreate">新增活动</button>
    </header>

    <p v-if="error && list.length" class="error-bar">
      <span>{{ error }}（列表为上一次结果）</span>
      <button class="btn-text" @click="load">重试</button>
    </p>

    <div v-if="error && !list.length && !loading" class="activities-error panel">
      <p class="activities-error-title">活动加载失败</p>
      <p class="activities-error-text">{{ error }}</p>
      <button class="btn-primary" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="还没有平台活动，新增一条开始">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="活动" min-width="0">
            <template #default="{ row }">
              <div class="activity-card">
                <div class="activity-line">
                  <span class="activity-card-title">{{ row.title }}</span>
                  <span class="chip type-chip">{{ typeText(row.type) }}</span>
                </div>
                <p v-if="row.subtitle" class="dim activity-card-sub">{{ row.subtitle }}</p>
                <div class="activity-card-meta">
                  <span class="status-pill" :class="statusCls(row.status)">{{ statusText(row.status) }}</span>
                  <span class="dim">排序 {{ Number(row.sortNo) || 0 }}</span>
                  <span class="dim">{{ fmtShort(row.startAt) }} 至 {{ fmtShort(row.endAt) }}</span>
                </div>
                <div class="activity-card-actions">
                  <button class="btn-ghost btn-sm" @click="openEdit(row)">编辑</button>
                  <button v-if="Number(row.status) !== 1" class="btn-ghost btn-sm"
                          :disabled="updatingId !== null" @click="changeStatus(row, 1)">上线</button>
                  <button v-if="Number(row.status) === 1" class="btn-ghost btn-sm is-danger"
                          :disabled="updatingId !== null" @click="changeStatus(row, 2)">下线</button>
                  <button v-if="Number(row.status) !== 0" class="btn-ghost btn-sm"
                          :disabled="updatingId !== null" @click="changeStatus(row, 0)">转草稿</button>
                </div>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="活动" min-width="240">
            <template #default="{ row }">
              <div class="activity-line">
                <span class="activity-title">{{ row.title }}</span>
                <span class="chip type-chip">{{ typeText(row.type) }}</span>
              </div>
              <div v-if="row.subtitle" class="dim subtitle">{{ row.subtitle }}</div>
            </template>
          </el-table-column>

          <el-table-column label="排序" width="80" align="right">
            <template #default="{ row }">{{ Number(row.sortNo) || 0 }}</template>
          </el-table-column>

          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <span class="status-pill" :class="statusCls(row.status)">{{ statusText(row.status) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="展示时间" min-width="180">
            <template #default="{ row }">
              <div class="time-line">{{ fmtShort(row.startAt) }}</div>
              <div class="dim time-line">至 {{ fmtShort(row.endAt) }}</div>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="250" fixed="right">
            <template #default="{ row }">
              <button class="btn-ghost btn-sm" @click="openEdit(row)">编辑</button>
              <button v-if="Number(row.status) !== 1" class="btn-ghost btn-sm"
                      :disabled="updatingId !== null" @click="changeStatus(row, 1)">上线</button>
              <button v-if="Number(row.status) === 1" class="btn-ghost btn-sm is-danger"
                      :disabled="updatingId !== null" @click="changeStatus(row, 2)">下线</button>
              <button v-if="Number(row.status) !== 0" class="btn-ghost btn-sm"
                      :disabled="updatingId !== null" @click="changeStatus(row, 0)">转草稿</button>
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

    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="min(640px, 92vw)"
               :close-on-click-modal="false">
      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="活动标题">
          <el-input v-model="form.title" maxlength="64" show-word-limit
                    placeholder="例如：双旦狂欢 · 全场满减" />
        </el-form-item>

        <el-form-item label="副标题">
          <el-input v-model="form.subtitle" maxlength="128" show-word-limit
                    placeholder="展示在标题下方，可留空" />
        </el-form-item>

        <div class="form-grid">
          <el-form-item label="类型">
            <el-select v-model="form.type" style="width:100%">
              <el-option v-for="t in TYPE_OPTIONS" :key="t.value"
                         :label="t.label" :value="t.value" />
            </el-select>
          </el-form-item>
          <el-form-item label="排序（越大越靠前）">
            <el-input-number v-model="form.sortNo" :min="0" :max="9999" :precision="0"
                             controls-position="right" style="width:100%" />
          </el-form-item>
        </div>

        <el-form-item label="图片地址">
          <el-input v-model="form.imageUrl" maxlength="512" placeholder="https://… 或站内相对路径，可留空" />
        </el-form-item>

        <div v-if="form.imageUrl" class="image-preview">
          <img v-if="!imageError" :src="form.imageUrl" alt="活动图片预览"
               @error="imageError = true" />
          <p v-else class="dim image-error">图片地址无法加载，请检查链接</p>
        </div>

        <el-form-item label="跳转链接">
          <el-input v-model="form.linkUrl" maxlength="512"
                    placeholder="站内路径（如 /coupons）或 https:// 链接，可留空" />
        </el-form-item>

        <div class="form-grid">
          <el-form-item label="开始时间">
            <el-date-picker v-model="form.startAt" type="datetime"
                            value-format="YYYY-MM-DDTHH:mm:ss" placeholder="展示开始时间"
                            style="width:100%" />
          </el-form-item>
          <el-form-item label="结束时间">
            <el-date-picker v-model="form.endAt" type="datetime"
                            value-format="YYYY-MM-DDTHH:mm:ss" placeholder="展示结束时间"
                            style="width:100%" />
          </el-form-item>
        </div>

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
            {{ submitting ? '保存中…' : (editing ? '保存修改' : '创建活动') }}
          </button>
        </div>
      </template>
    </el-dialog>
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
.activity-line {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}
.activity-title {
  font-family: var(--font-display);
  font-size: 18px;
  font-weight: 700;
  line-height: 1.35;
  word-break: break-word;
}
.subtitle {
  margin-top: 4px;
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 1;
  -webkit-box-orient: vertical;
}
.type-chip {
  font-size: 12px;
  padding: 2px 8px;
  background: #fff;
  border-color: var(--ink);
}
/* 窄屏活动卡：标题·类型 / 副标题 / 状态·排序·展示时间 / 操作 */
.activity-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 4px 0;
}
.activity-card-title {
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 700;
  line-height: 1.35;
  word-break: break-word;
}
.activity-card-sub {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
}
.activity-card-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 13px;
  line-height: 1.6;
}
.activity-card-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 2px;
}
.activity-card-actions .btn-ghost { padding: 5px 12px; font-size: 13px; }
.time-line {
  font-size: 13px;
  color: var(--ink-soft);
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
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
.activities-error { padding: 48px 24px; text-align: center; }
.activities-error-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 22px;
  letter-spacing: .02em;
}
.activities-error-text { margin: 12px 0 24px; font-size: 14px; color: var(--ink-mute); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }
.form-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 0 24px; }
.image-preview {
  margin: 0 0 18px;
  border: 2px solid var(--ink);
  overflow: hidden;
  background: var(--ink-3);
}
.image-preview img {
  display: block;
  width: 100%;
  max-height: 180px;
  object-fit: cover;
}
.image-error { margin: 0; padding: 24px 16px; text-align: center; }
.dialog-error {
  margin: 14px 0 0;
  padding: 10px 14px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 14px;
  color: var(--danger);
}
.dialog-actions { display: flex; justify-content: flex-end; gap: 12px; }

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
  .form-grid { grid-template-columns: 1fr; }
}
</style>
