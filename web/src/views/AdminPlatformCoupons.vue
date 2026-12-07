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
    <section class="head">
      <div class="head-copy">
        <p class="eyebrow">Admin</p>
        <h1 class="hero-title" style="font-size:clamp(28px,4vw,42px);margin-top:14px">
          平台<span class="gold-text">券</span>
        </h1>
        <p class="hero-sub">
          全平台通用券：不限商家、全站结算可用。这里维护发行量、门槛、优惠与有效期；
          停用后不再发放，已领取的券仍可正常使用。
        </p>
      </div>
      <button class="btn-gold create-btn" @click="openCreate">新增平台券</button>
    </section>

    <div class="filters panel">
      <el-select v-model="status" class="f-status" placeholder="全部状态">
        <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>

      <el-input v-model="keywordInput" class="f-keyword" placeholder="券名称关键词"
                clearable @keyup.enter="search" />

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

    <div v-if="error && !list.length && !loading" class="coupons-error panel">
      <p class="coupons-error-title">平台券加载失败</p>
      <p class="coupons-error-text">{{ error }}</p>
      <button class="btn-gold" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="还没有平台券，新增一张开始">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="券名称" min-width="200">
            <template #default="{ row }">
              <div class="coupon-title">{{ row.title }}</div>
              <span class="chip scope-chip">全平台通用</span>
            </template>
          </el-table-column>

          <el-table-column label="门槛" width="100">
            <template #default="{ row }"><span class="amount">{{ money(row.thresholdAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="优惠" width="100">
            <template #default="{ row }"><span class="amount">{{ money(row.discountAmount) }}</span></template>
          </el-table-column>

          <el-table-column label="总量 / 已发" min-width="140">
            <template #default="{ row }">
              <div class="quota">
                已发 {{ Number(row.issuedCount) || 0 }} / {{ Number(row.totalCount) || 0 }}
              </div>
              <el-progress :percentage="progress(row)" :stroke-width="5" :show-text="false" />
            </template>
          </el-table-column>

          <el-table-column label="每人限领" width="88">
            <template #default="{ row }">{{ Number(row.perUserLimit) || 1 }} 张</template>
          </el-table-column>

          <el-table-column label="有效期" width="84">
            <template #default="{ row }">{{ Number(row.validDays) || 0 }} 天</template>
          </el-table-column>

          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <span class="status-pill" :class="statusCls(row.status)">{{ statusText(row.status) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="创建时间" width="170">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="140" fixed="right">
            <template #default="{ row }">
              <button class="btn-text" @click="openEdit(row)">编辑</button>
              <button class="btn-text" :class="{ danger: Number(row.status) === 1 }"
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

    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="min(600px, 94vw)"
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
          全平台通用券对所有商家生效（merchantId 为空），发放后用户在券中心领取；
          编辑发行总量时不能小于已发放数量。
        </p>
      </el-form>

      <p v-if="formError" class="dialog-error">{{ formError }}</p>

      <template #footer>
        <div class="dialog-actions">
          <button class="btn-ghost" :disabled="submitting" @click="dialogVisible = false">取消</button>
          <button class="btn-gold" :disabled="submitting" @click="submit">
            {{ submitting ? '保存中…' : (editing ? '保存修改' : '创建平台券') }}
          </button>
        </div>
      </template>
    </el-dialog>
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
.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  padding: 14px 16px;
  margin-bottom: 18px;
}
.f-status { flex: 0 0 130px; width: 130px; }
.f-keyword { flex: 0 0 220px; width: 220px; }
.filter-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-left: auto;
  flex: 0 0 auto;
  flex-wrap: wrap;
}
.table-wrap { overflow-x: auto; }
.coupon-title {
  font-family: var(--font-serif);
  font-size: 15px;
  letter-spacing: .02em;
  margin-bottom: 6px;
  word-break: break-all;
}
.scope-chip {
  font-size: 10px;
  padding: 1px 7px;
}
.amount { font-family: var(--font-serif); color: var(--gold-4); }
.quota { margin-bottom: 5px; font-size: 12px; color: var(--text-2); }
/* 默认轨道几乎透明，0% 时那条进度条看起来像一条多余的横线 */
.table-wrap :deep(.el-progress-bar__outer) { background-color: rgba(255, 255, 255, .09); }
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
.coupons-error { padding: 44px 28px; text-align: center; }
.coupons-error-title {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 20px;
  letter-spacing: .06em;
}
.coupons-error-text { margin: 10px 0 20px; font-size: 12.5px; color: var(--text-3); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }
.form-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 0 16px; }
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

@media (max-width: 900px) {
  .f-status, .f-keyword { flex: 1 1 100%; width: 100%; }
  .filter-actions { flex: 1 1 100%; margin-left: 0; width: 100%; }
  .filter-actions .btn-gold, .filter-actions .btn-ghost { flex: 1; }
}
@media (max-width: 640px) {
  .head { align-items: flex-start; }
  .create-btn { width: 100%; }
  .form-grid { grid-template-columns: 1fr; }
}
</style>
