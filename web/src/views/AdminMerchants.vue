<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const router = useRouter()

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 1, label: '正常' },
  { value: 0, label: '已停用' }
]

const OPEN_STATUS_OPTIONS = [
  { value: '', label: '全部营业状态' },
  { value: 0, label: '待开业' },
  { value: 1, label: '营业中' },
  { value: 2, label: '停业' }
]

// 状态色阶统一走共享 .status-pill：status-10 荧光绿＝需注意，
// status-20 黑底＝强提示，status-30 灰字＝已结束，留空＝中性正常态。
const PLATFORM_STATUS = {
  1: { text: '正常', cls: '' },
  0: { text: '已停用', cls: 'status-20' }
}

const OPEN_STATUS = {
  0: { text: '待开业', cls: 'status-10' },
  1: { text: '营业中', cls: '' },
  2: { text: '停业', cls: 'status-30' }
}

// 入驻审核：已通过不额外占位（正常态），待审核/已驳回才显示 pill。
// 用「明确等于 0/2」而不是「不等于 1」：旧后端返回的实体还没有 auditStatus，
// 拿不到字段时应当什么都不显示，不能把全部商家都标成待审核。
const AUDIT_STATUS = {
  0: { text: '待审核', cls: 'status-10' },
  1: { text: '已通过', cls: '' },
  2: { text: '已驳回', cls: 'status-20' }
}
const needsAudit = (row) => row.auditStatus === 0 || row.auditStatus === 2

const keyword = ref('')
const status = ref('')
const openStatus = ref('')
const filtersOpen = ref(false)
const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const error = ref('')
const updatingId = ref(null)
let loadSeq = 0

// 窄屏不再横排 9 列：小屏只能看到店名，操作列被裁到屏幕外点不到
const narrow = ref(false)
let narrowQuery = null
function syncNarrow(event) {
  narrow.value = event.matches
}

// 关键词常驻在筛选条上，折叠区只剩这两个下拉，计数让收起时也知道有限制条件
const activeFilterCount = computed(
  () => (status.value === '' ? 0 : 1) + (openStatus.value === '' ? 0 : 1)
)

function currentParams() {
  return {
    keyword: keyword.value.trim() || undefined,
    status: status.value === '' ? undefined : status.value,
    openStatus: openStatus.value === '' ? undefined : openStatus.value,
    page: page.value,
    size: size.value
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await api.adminMerchants(currentParams())
    // 快速切筛选 / 翻页时，只让最后一次请求的结果落地
    if (seq !== loadSeq) return
    list.value = Array.isArray(res?.records) ? res.records : []
    total.value = Number(res?.total || 0)
  } catch (e) {
    if (seq !== loadSeq) return
    // 失败必须走错误态：渲染成「没有符合条件的商家」会让人以为筛错了
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '商家加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function search() {
  page.value = 1
  load()
}

function reset() {
  keyword.value = ''
  status.value = ''
  openStatus.value = ''
  page.value = 1
  load()
}

function refresh() {
  load()
}

/** 状态筛选下最后一行被改走后，当前页可能越界，回退一页再拉 */
async function reloadAfterChange() {
  if (status.value !== '' && list.value.length === 1 && page.value > 1) page.value -= 1
  await load()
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

async function toggleStatus(row) {
  const target = row.status === 1 ? 0 : 1
  const action = target === 1 ? '启用' : '停用'
  try {
    await ElMessageBox.confirm(
      target === 1
        ? `启用后「${row.name}」会重新出现在 C 端列表和详情，商户可正常登录。确定启用？`
        : `停用后「${row.name}」会从 C 端列表和详情消失，商户登录与商户端操作也会被拒绝。确定停用？`,
      action + '商家',
      { confirmButtonText: '确定' + action, cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  if (updatingId.value !== null) return
  updatingId.value = row.id
  try {
    await api.adminUpdateMerchantStatus(row.id, target)
    ElMessage.success('已' + action)
    await reloadAfterChange()
  } catch { /* 已提示 */ } finally {
    updatingId.value = null
  }
}

const rating = (v) => (v === null || v === undefined || v === '' ? '—' : Number(v).toFixed(1))

/* ---------------- 入驻审核 ---------------- */
const auditVisible = ref(false)
const auditRow = ref(null)
const auditing = ref(false)
const auditForm = ref({ approved: true, remark: '' })

function openAudit(row) {
  if (row?.id == null) return
  auditRow.value = row
  // 复审已驳回的店默认还是「通过」，避免手快又驳回一次
  auditForm.value = { approved: true, remark: '' }
  auditVisible.value = true
}

async function submitAudit() {
  if (auditing.value || !auditRow.value) return
  auditing.value = true
  try {
    await api.adminMerchantAudit(
      auditRow.value.id,
      auditForm.value.approved,
      auditForm.value.remark.trim() || undefined
    )
    ElMessage.success(auditForm.value.approved ? '已通过审核' : '已驳回入驻申请')
    auditVisible.value = false
    await load()
  } catch { /* 已提示 */ } finally {
    auditing.value = false
  }
}

function openDetail(row) {
  if (row?.id == null) return
  router.push('/admin/merchants/' + row.id)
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
        <h1 class="page-title">平台<span class="accent-text">商家</span></h1>
      </div>
      <p v-if="total" class="page-count" aria-label="商家总数">
        <strong>{{ total }}</strong><span>家门店</span>
      </p>
    </header>

    <div class="filters panel">
      <div class="filter-row">
        <el-input v-model="keyword" class="f-keyword" placeholder="搜店名 / 地址"
                  clearable @keyup.enter="search" />
        <button class="btn-primary filter-btn" @click="search">查询</button>
        <button class="btn-ghost filter-toggle" :aria-expanded="filtersOpen"
                aria-controls="merchant-filter-more" @click="filtersOpen = !filtersOpen">
          筛选<span v-if="activeFilterCount" class="filter-count">{{ activeFilterCount }}</span>
        </button>
        <div class="filter-actions">
          <button class="btn-text" @click="reset">重置</button>
          <button class="btn-text" @click="refresh">刷新</button>
        </div>
      </div>

      <div v-show="filtersOpen" id="merchant-filter-more" class="filter-row filter-more">
        <el-select v-model="status" class="f-status" placeholder="全部状态">
          <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                     :label="s.label" :value="s.value" />
        </el-select>
        <el-select v-model="openStatus" class="f-status" placeholder="全部营业状态">
          <el-option v-for="s in OPEN_STATUS_OPTIONS" :key="String(s.value)"
                     :label="s.label" :value="s.value" />
        </el-select>
      </div>
    </div>

    <p v-if="error && list.length" class="error-bar">
      <span>{{ error }}（列表为上一次结果）</span>
      <button class="btn-text" @click="load">重试</button>
    </p>

    <div v-if="error && !list.length && !loading" class="merchants-error panel">
      <span class="state-mark" aria-hidden="true"></span>
      <p class="merchants-error-title">商家加载失败</p>
      <p class="merchants-error-text">{{ error }}</p>
      <button class="btn-primary" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="没有符合条件的商家">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="商家" min-width="0">
            <template #default="{ row }">
              <div class="merchant-cell">
                <span class="merchant-cell-head">
                  <router-link :to="'/admin/merchants/' + row.id" class="merchant-name merchant-link">
                    {{ row.name }}
                  </router-link>
                  <span class="status-pill" :class="PLATFORM_STATUS[row.status]?.cls">
                    {{ PLATFORM_STATUS[row.status]?.text || '—' }}
                  </span>
                  <span v-if="needsAudit(row)" class="status-pill"
                        :class="AUDIT_STATUS[row.auditStatus]?.cls">
                    {{ AUDIT_STATUS[row.auditStatus]?.text || '待审核' }}
                  </span>
                </span>
                <span class="merchant-cell-meta dim">
                  {{ row.category || '未分类' }} · #{{ row.id }} · 评分 {{ rating(row.rating) }}
                </span>
                <span class="merchant-cell-addr">{{ row.address || '—' }}</span>
                <span class="merchant-cell-meta dim">
                  {{ row.phone || '—' }} · {{ OPEN_STATUS[row.openStatus]?.text || '—' }}
                </span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="190">
            <template #default="{ row }">
              <button class="btn-text" @click="openDetail(row)">详情</button>
              <button v-if="needsAudit(row)" class="btn-ghost btn-sm row-action"
                      :disabled="updatingId !== null" @click="openAudit(row)">
                {{ row.auditStatus === 2 ? '复审' : '审核' }}
              </button>
              <button class="btn-ghost btn-sm row-action" :class="{ 'is-danger': row.status === 1 }"
                      :disabled="updatingId !== null" @click="toggleStatus(row)">
                {{ row.status === 1 ? '停用' : '启用' }}
              </button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="店名" min-width="200">
            <template #default="{ row }">
              <router-link :to="'/admin/merchants/' + row.id" class="merchant-name merchant-link">
                {{ row.name }}
              </router-link>
              <div class="merchant-sub">
                {{ row.category || '未分类' }} · #{{ row.id }} · 评分 {{ rating(row.rating) }}
              </div>
            </template>
          </el-table-column>

          <el-table-column label="地址" min-width="240">
            <template #default="{ row }"><span class="addr" :title="row.address || ''">{{ row.address || '—' }}</span></template>
          </el-table-column>

          <el-table-column label="电话" width="116">
            <template #default="{ row }"><span class="dim">{{ row.phone || '—' }}</span></template>
          </el-table-column>

          <el-table-column label="状态" width="210">
            <template #default="{ row }">
              <div class="status-cell">
                <span class="status-pill" :class="PLATFORM_STATUS[row.status]?.cls">
                  {{ PLATFORM_STATUS[row.status]?.text || '—' }}
                </span>
                <span class="open-state">{{ OPEN_STATUS[row.openStatus]?.text || '—' }}</span>
                <span v-if="needsAudit(row)" class="status-pill"
                      :class="AUDIT_STATUS[row.auditStatus]?.cls">
                  {{ AUDIT_STATUS[row.auditStatus]?.text || '待审核' }}
                </span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="210" fixed="right">
            <template #default="{ row }">
              <button class="btn-text" @click="openDetail(row)">详情</button>
              <button v-if="needsAudit(row)" class="btn-ghost btn-sm row-action"
                      :disabled="updatingId !== null" @click="openAudit(row)">
                {{ row.auditStatus === 2 ? '复审' : '审核' }}
              </button>
              <button class="btn-ghost btn-sm row-action" :class="{ 'is-danger': row.status === 1 }"
                      :disabled="updatingId !== null" @click="toggleStatus(row)">
                {{ row.status === 1 ? '停用' : '启用' }}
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

    <!-- 入驻审核：通过=1 可登录；驳回=2 商家登录时会看到这里填的原因，之后仍可复审为通过 -->
    <el-dialog v-model="auditVisible" width="min(440px, 92vw)" align-center
               title="入驻审核" class="audit-dialog">
      <p class="audit-merchant">
        {{ auditRow?.name }} <span class="dim">#{{ auditRow?.id }}</span>
      </p>
      <el-radio-group v-model="auditForm.approved" class="audit-radios">
        <el-radio :value="true">通过</el-radio>
        <el-radio :value="false">驳回</el-radio>
      </el-radio-group>
      <el-input v-model="auditForm.remark" type="textarea" :rows="3" maxlength="200" show-word-limit
                :placeholder="auditForm.approved ? '审核备注（可选）' : '驳回原因，商家登录时能看到（可选）'" />
      <p class="audit-hint">
        {{ auditForm.approved
          ? '通过后该商家可以用手机号和密码登录商家后台。'
          : '驳回后该商家下次登录会看到这里填写的原因。' }}
      </p>
      <template #footer>
        <button class="btn-text" @click="auditVisible = false">取消</button>
        <button class="btn-primary" :disabled="auditing" @click="submitAudit">
          {{ auditing ? '提交中…' : '确定' }}
        </button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* ---------- 入驻审核弹窗 ---------- */
.audit-merchant { margin: 0 0 14px; font-size: 15px; font-weight: 700; }
.audit-radios { margin-bottom: 12px; }
.audit-hint { margin: 10px 0 0; font-size: 12px; line-height: 1.6; color: var(--text-3); }

/* ---------- 页头 ---------- */
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
  flex-wrap: wrap;
  padding: 8px 0 24px;
  border-bottom: 2px solid var(--ink);
}
.page-head-main { min-width: 0; }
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

/* ---------- 筛选 ---------- */
.filters {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin: 24px 0 16px;
  padding: 16px;
}
.filter-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}
.f-keyword { flex: 1 1 220px; max-width: 420px; }
.f-status { flex: 0 0 148px; width: 148px; }
.filter-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
  flex-wrap: wrap;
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
.filter-btn,
.filter-toggle { height: 40px; padding: 0 20px; }
.filter-toggle[aria-expanded="true"] { background: var(--lime); color: var(--ink); }
.filter-count {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  margin-left: 7px;
  padding: 0 4px;
  border: 1.5px solid var(--ink);
  background: var(--lime);
  font-size: 12px;
  font-weight: 800;
  line-height: 1;
}
.filter-toggle[aria-expanded="true"] .filter-count { background: #fff; }
.filter-actions .btn-text { font-size: 14px; }
.filter-more {
  padding-top: 12px;
  border-top: 1px solid var(--line);
}

/* ---------- 表格 ---------- */
.table-wrap { overflow-x: auto; }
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
.merchant-name {
  font-family: var(--font-display);
  font-size: 15px;
  font-weight: 700;
}
.merchant-link { color: inherit; text-decoration: none; }
.merchant-link:hover { box-shadow: inset 0 -2px 0 var(--lime); }
.merchant-sub {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--ink-mute);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.addr {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.status-cell {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.open-state { font-size: 12px; color: var(--ink-mute); white-space: nowrap; }
.row-action {
  padding: 4px 12px;
  font-size: 14px;
  white-space: nowrap;
}
.row-action.is-danger { color: var(--danger); border-color: var(--danger); }
.row-action.is-danger:hover { background: var(--danger); color: #fff; }
.row-action[disabled] { opacity: .35; cursor: not-allowed; }

/* 窄屏单列商家卡：店名 + 状态、品类/ID/评分、地址、电话/营业状态压成一列 */
.merchant-cell {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 4px 0;
}
.merchant-cell-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.merchant-cell-meta { font-size: 12px; line-height: 1.5; }
.merchant-cell-addr {
  font-size: 12px;
  line-height: 1.5;
  color: var(--ink-mute);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ---------- 状态 / 错误 ---------- */
.state-mark {
  display: block;
  width: 16px;
  height: 16px;
  margin: 0 auto;
  transform: rotate(45deg);
  border: 2px solid var(--ink);
  background: var(--lime);
}
.error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 0 16px;
  padding: 12px 16px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 13px;
  line-height: 1.6;
  color: var(--danger);
}
.merchants-error { padding: 48px 24px; text-align: center; }
.merchants-error-title { margin: 20px 0 0; font-size: 20px; letter-spacing: .02em; }
.merchants-error-text { margin: 8px 0 20px; font-size: 14px; color: var(--ink-mute); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* ---------- 响应式 ---------- */
@media (max-width: 900px) {
  .page-head { align-items: flex-start; gap: 16px; padding-top: 0; }
  .page-count { padding-left: 0; border-left: 0; }
}
@media (max-width: 760px) {
  .f-keyword { flex: 1 1 100%; max-width: none; }
  .f-status { flex: 1 1 100%; width: 100%; }
  .filter-actions { margin-left: 0; }
  .filter-btn,
  .filter-toggle { flex: 1 1 0; padding: 0 12px; }
}
</style>
