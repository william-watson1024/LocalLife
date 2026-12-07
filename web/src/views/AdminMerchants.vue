<script setup>
import { onMounted, ref } from 'vue'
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

const keyword = ref('')
const status = ref('')
const openStatus = ref('')
const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const updatingId = ref(null)
let loadSeq = 0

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
  try {
    const res = await api.adminMerchants(currentParams())
    // 快速切筛选 / 翻页时，只让最后一次请求的结果落地
    if (seq !== loadSeq) return
    list.value = res.records
    total.value = res.total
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

function openDetail(row) {
  if (row?.id == null) return
  router.push('/admin/merchants/' + row.id)
}

onMounted(load)
</script>

<template>
  <div class="page">
    <header class="page-head">
      <p class="eyebrow">商家名录<template v-if="total"> · {{ total }} 家</template></p>
      <h1 class="page-title">平台<span class="accent-text">商家</span></h1>
      <p class="page-sub">停用后立即从 C 端下架，并拒绝该商家的商户端登录与操作；不做删除。</p>
    </header>

    <div class="filters panel">
      <el-input v-model="keyword" class="f-keyword" placeholder="搜店名 / 地址"
                clearable @keyup.enter="search" />
      <el-select v-model="status" class="f-status" placeholder="全部状态">
        <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>
      <el-select v-model="openStatus" class="f-status" placeholder="全部营业状态">
        <el-option v-for="s in OPEN_STATUS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>

      <div class="filter-actions">
        <button class="btn-primary" @click="search">查询</button>
        <button class="btn-ghost" @click="reset">重置</button>
        <button class="btn-ghost" @click="refresh">刷新</button>
      </div>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有符合条件的商家">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="ID" prop="id" width="60" />

          <el-table-column label="店名" min-width="150">
            <template #default="{ row }">
              <router-link :to="'/admin/merchants/' + row.id" class="merchant-name merchant-link">
                {{ row.name }}
              </router-link>
            </template>
          </el-table-column>

          <el-table-column label="品类" width="70">
            <template #default="{ row }"><span class="dim">{{ row.category || '—' }}</span></template>
          </el-table-column>

          <el-table-column label="地址" min-width="170">
            <template #default="{ row }">{{ row.address || '—' }}</template>
          </el-table-column>

          <el-table-column label="电话" width="110">
            <template #default="{ row }"><span class="dim">{{ row.phone || '—' }}</span></template>
          </el-table-column>

          <el-table-column label="评分" width="64" align="right">
            <template #default="{ row }">
              <span class="rating">{{ rating(row.rating) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="80">
            <template #default="{ row }">
              <span class="status-pill" :class="PLATFORM_STATUS[row.status]?.cls">
                {{ PLATFORM_STATUS[row.status]?.text || '—' }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="营业状态" width="86">
            <template #default="{ row }">
              <span class="status-pill" :class="OPEN_STATUS[row.openStatus]?.cls">
                {{ OPEN_STATUS[row.openStatus]?.text || '—' }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="148" fixed="right">
            <template #default="{ row }">
              <button class="btn-ghost btn-sm" @click="openDetail(row)">详情</button>
              <button class="btn-ghost btn-sm" :class="{ 'is-danger': row.status === 1 }"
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
.f-keyword { flex: 1 1 220px; max-width: 380px; }
.f-status { flex: 0 0 148px; width: 148px; }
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
.merchant-name {
  font-family: var(--font-display);
  font-size: 15px;
  font-weight: 700;
}
.merchant-link { color: inherit; text-decoration: none; }
.merchant-link:hover { box-shadow: inset 0 -2px 0 var(--lime); }
.rating { font-weight: 700; font-variant-numeric: tabular-nums; }
.btn-ghost.is-danger { color: var(--danger); border-color: var(--danger); }
.btn-ghost.is-danger:hover { background: var(--danger); color: #fff; }
.btn-ghost[disabled] { opacity: .35; cursor: not-allowed; }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

@media (max-width: 760px) {
  .f-keyword, .f-status { flex: 1 1 100%; width: 100%; max-width: none; }
  .filter-actions {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    margin-left: 0;
    width: 100%;
  }
  .filter-actions .btn-primary,
  .filter-actions .btn-ghost { width: 100%; padding: 0 8px; }
}
/* 窄屏下操作列不再吸边：固定列会盖住大半屏，店名被截断 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
}
</style>
