<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi } from '../api'
import PageState from '../components/PageState.vue'

/**
 * 平台券状态按项目券模板口径：1 启用（用户可领）、0 停用。
 * 列表只返回 merchantId 为空的平台券，界面上统一标注「全平台通用」。
 */
const STATUS = {
  1: { text: '启用中', cls: 'is-on' },
  0: { text: '已停用', cls: 'is-off' }
}

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 1, label: '启用中' },
  { value: 0, label: '已停用' }
]

const keywordInput = ref('')
const keyword = ref('')
const status = ref('')
const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const error = ref('')
const updatingId = ref(null)
let loadSeq = 0

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')
const money = (v) => '¥' + Number(v || 0).toFixed(2)
const statusText = (v) => STATUS[Number(v)]?.text || '—'
const statusCls = (v) => STATUS[Number(v)]?.cls || ''

function progress(row) {
  const totalCount = Number(row.totalCount) || 0
  const issued = Number(row.issuedCount) || 0
  if (totalCount <= 0) return 0
  return Math.min(100, Math.round((issued / totalCount) * 100))
}

function currentParams() {
  return {
    status: status.value === '' ? undefined : status.value,
    keyword: keyword.value || undefined,
    page: page.value,
    size: size.value
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.platformCoupons(currentParams())
    if (seq !== loadSeq) return
    list.value = Array.isArray(res?.records) ? res.records : []
    total.value = Number(res?.total || 0)
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '平台券加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function search() {
  keyword.value = keywordInput.value.trim()
  page.value = 1
  load()
}

function reset() {
  keywordInput.value = ''
  keyword.value = ''
  status.value = ''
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

/** 状态筛选下把当前页最后一条改走会越界，回退一页再拉 */
async function reloadAfterChange() {
  if (status.value !== '' && list.value.length === 1 && page.value > 1) page.value -= 1
  await load()
}

/* ---------- 新增 / 编辑 ---------- */
const dialogVisible = ref(false)
const submitting = ref(false)
const editing = ref(null)
const formError = ref('')

function defaultForm() {
  return {
    title: '',
    thresholdAmount: 100,
    discountAmount: 20,
    totalCount: 100,
    perUserLimit: 1,
    validDays: 30,
    status: 1
  }
}

const form = reactive(defaultForm())
const dialogTitle = computed(() => (editing.value ? '编辑平台券' : '新增平台券'))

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
    thresholdAmount: Number(row.thresholdAmount) || 0,
    discountAmount: Number(row.discountAmount) || 0,
    totalCount: Number(row.totalCount) || 0,
    perUserLimit: Number(row.perUserLimit) || 1,
    validDays: Number(row.validDays) || 1,
    status: Number(row.status) === 0 ? 0 : 1
  })
  formError.value = ''
  dialogVisible.value = true
}

function validate() {
  const title = String(form.title || '').trim()
  if (!title) return '请输入券名称'
  if (title.length > 64) return '券名称不能超过 64 个字符'

  const threshold = Number(form.thresholdAmount)
  if (!Number.isFinite(threshold) || threshold <= 0) return '门槛金额必须大于 0'
  const discount = Number(form.discountAmount)
  if (!Number.isFinite(discount) || discount <= 0) return '优惠金额必须大于 0'
  if (discount > threshold) return '优惠金额不能大于门槛金额'

  const totalCount = Number(form.totalCount)
  if (!Number.isInteger(totalCount) || totalCount < 1) return '发行总量必须是大于 0 的整数'
  if (!Number.isInteger(Number(form.perUserLimit)) || Number(form.perUserLimit) < 1) {
    return '每人限领必须是大于 0 的整数'
  }
  if (!Number.isInteger(Number(form.validDays)) || Number(form.validDays) < 1) {
    return '有效天数必须是大于 0 的整数'
  }
  if (editing.value) {
    const issued = Number(editing.value.issuedCount) || 0
    if (totalCount < issued) return `发行总量不能小于已发放的 ${issued} 张`
  }
  if (![0, 1].includes(Number(form.status))) return '请选择状态'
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
    thresholdAmount: Number(form.thresholdAmount),
    discountAmount: Number(form.discountAmount),
    totalCount: Number(form.totalCount),
    perUserLimit: Number(form.perUserLimit),
    validDays: Number(form.validDays),
    status: Number(form.status)
  }
  const isEdit = !!editing.value
  submitting.value = true
  formError.value = ''
  try {
    if (isEdit) {
      await adminApi.updatePlatformCoupon(editing.value.id, payload)
      ElMessage.success('平台券已更新')
    } else {
      await adminApi.createPlatformCoupon(payload)
      ElMessage.success('平台券已创建')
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

/* ---------- 启用 / 停用 ---------- */
async function toggleStatus(row) {
  if (row?.id == null) return
  const target = Number(row.status) === 1 ? 0 : 1
  const action = target === 1 ? '启用' : '停用'
  try {
    await ElMessageBox.confirm(
      target === 1
        ? `启用后「${row.title}」会出现在券中心，所有用户都可以领取。确定启用？`
        : `停用后用户不能再领取「${row.title}」，已领取的券不受影响。确定停用？`,
      action + '平台券',
      { confirmButtonText: '确定' + action, cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  if (updatingId.value !== null) return
  updatingId.value = row.id
  try {
    await adminApi.updatePlatformCouponStatus(row.id, target)
    ElMessage.success('已' + action)
    await reloadAfterChange()
  } catch {
    // 可能已被其他管理员改动：刷新回真实状态
    await reloadAfterChange()
  } finally {
    updatingId.value = null
  }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <header class="page-head">
      <div class="page-head-main">
        <p class="eyebrow">平台券</p>
        <h1 class="page-title">平台<span class="accent-text">券</span></h1>
        <p class="page-sub">
          全平台通用券：不限商家、全站结算可用。这里维护发行量、门槛、优惠与有效期；
          停用后不再发放，已领取的券仍可正常使用。
        </p>
      </div>
      <button class="btn-primary page-head-action" @click="openCreate">新增平台券</button>
    </header>

    <div class="filters panel">
      <el-select v-model="status" class="f-status" placeholder="全部状态">
        <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>

      <el-input v-model="keywordInput" class="f-keyword" placeholder="券名称关键词"
                clearable @keyup.enter="search" />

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

    <div v-if="error && !list.length && !loading" class="coupons-error panel">
      <p class="coupons-error-title">平台券加载失败</p>
      <p class="coupons-error-text">{{ error }}</p>
      <button class="btn-primary" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="还没有平台券，新增一张开始">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="券名称" min-width="190">
            <template #default="{ row }">
              <div class="coupon-title">{{ row.title }}</div>
              <span class="chip scope-chip">全平台通用</span>
            </template>
          </el-table-column>

          <el-table-column label="门槛" width="100" align="right">
            <template #default="{ row }"><span class="amount">{{ money(row.thresholdAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="优惠" width="100" align="right">
            <template #default="{ row }"><span class="amount">{{ money(row.discountAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="总量 / 已发" min-width="140">
            <template #default="{ row }">
              <div class="quota">
                已发 {{ Number(row.issuedCount) || 0 }} / {{ Number(row.totalCount) || 0 }}
              </div>
              <el-progress :percentage="progress(row)" :stroke-width="6"
                           color="var(--ink)" :show-text="false" />
            </template>
          </el-table-column>

          <el-table-column label="每人限领" width="96" align="right">
            <template #default="{ row }">{{ Number(row.perUserLimit) || 1 }} 张</template>
          </el-table-column>

          <el-table-column label="有效期" width="88" align="right">
            <template #default="{ row }">{{ Number(row.validDays) || 0 }} 天</template>
          </el-table-column>

          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <span class="status-pill" :class="statusCls(row.status)">{{ statusText(row.status) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="创建时间" width="160">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="152" fixed="right">
            <template #default="{ row }">
              <button class="btn-ghost btn-sm" @click="openEdit(row)">编辑</button>
              <button class="btn-ghost btn-sm" :class="{ 'is-danger': Number(row.status) === 1 }"
                      :disabled="updatingId !== null" @click="toggleStatus(row)">
                {{ Number(row.status) === 1 ? '停用' : '启用' }}
              </button>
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

    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="min(600px, 92vw)"
               :close-on-click-modal="false">
      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="券名称">
          <el-input v-model="form.title" maxlength="64" show-word-limit
                    placeholder="例如：全平台满 100 减 20" />
        </el-form-item>

        <div class="form-grid">
          <el-form-item label="门槛金额（元）">
            <el-input-number v-model="form.thresholdAmount" :min="0.01" :max="999999"
                             :precision="2" :step="10" controls-position="right"
                             style="width:100%" />
          </el-form-item>
          <el-form-item label="优惠金额（元）">
            <el-input-number v-model="form.discountAmount" :min="0.01" :max="999999"
                             :precision="2" :step="5" controls-position="right"
                             style="width:100%" />
          </el-form-item>
          <el-form-item label="发行总量（张）">
            <el-input-number v-model="form.totalCount" :min="1" :max="1000000"
                             :precision="0" :step="100" controls-position="right"
                             style="width:100%" />
          </el-form-item>
          <el-form-item label="每人限领（张）">
            <el-input-number v-model="form.perUserLimit" :min="1" :max="10"
                             :precision="0" controls-position="right"
                             style="width:100%" />
          </el-form-item>
          <el-form-item label="有效天数（领取后）">
            <el-input-number v-model="form.validDays" :min="1" :max="365"
                             :precision="0" controls-position="right"
                             style="width:100%" />
          </el-form-item>
          <el-form-item label="状态">
            <el-radio-group v-model="form.status">
              <el-radio :value="1">启用</el-radio>
              <el-radio :value="0">停用</el-radio>
            </el-radio-group>
          </el-form-item>
        </div>

        <p class="form-tip">
          全平台通用券对所有商家生效；发放后用户在券中心领取。
          编辑发行总量时不能小于已发放数量。
        </p>
      </el-form>

      <p v-if="formError" class="dialog-error">{{ formError }}</p>

      <template #footer>
        <div class="dialog-actions">
          <button class="btn-ghost" :disabled="submitting" @click="dialogVisible = false">取消</button>
          <button class="btn-primary" :disabled="submitting" @click="submit">
            {{ submitting ? '保存中…' : (editing ? '保存修改' : '创建平台券') }}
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
.page-head-action { margin-bottom: 4px; }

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
.f-status { flex: 0 0 148px; width: 148px; }
.f-keyword { flex: 1 1 220px; max-width: 380px; }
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
.table-wrap .btn-ghost + .btn-ghost { margin-left: 6px; }
.coupon-title {
  font-family: var(--font-display);
  font-size: 16px;
  font-weight: 700;
  line-height: 1.4;
  margin-bottom: 6px;
  word-break: break-word;
}
.scope-chip {
  font-size: 12px;
  padding: 2px 10px;
  background: #fff;
  border-color: var(--ink);
  color: var(--ink-soft);
}
.amount {
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.quota {
  margin-bottom: 6px;
  font-size: 13px;
  color: var(--ink-soft);
  font-variant-numeric: tabular-nums;
}
/* 进度条：黑条 + 浅灰轨道 */
.table-wrap :deep(.el-progress-bar__outer) {
  background-color: var(--ink-4);
  border-radius: 0;
}
.table-wrap :deep(.el-progress-bar__inner) { border-radius: 0; }
.status-pill.is-on {
  color: var(--ink);
  background: var(--lime);
  border-color: var(--ink);
}
.status-pill.is-off {
  color: var(--ink-mute);
  background: var(--ink-4);
  border-color: var(--line-2);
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
.coupons-error { padding: 48px 24px; text-align: center; }
.coupons-error-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 22px;
  letter-spacing: .02em;
}
.coupons-error-text { margin: 12px 0 24px; font-size: 14px; color: var(--ink-mute); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }
.form-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 0 24px; }
.form-tip {
  margin: 4px 0 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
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

/* 窄屏下操作列不再吸边，否则固定列会盖住大半张表 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
  .f-status,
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
@media (max-width: 640px) {
  .page-head { align-items: flex-start; }
  .page-head-action { width: 100%; }
  .form-grid { grid-template-columns: 1fr; }
}
</style>
