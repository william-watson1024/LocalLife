<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi } from '../api'
import PageState from '../components/PageState.vue'

/**
 * 用户表沿用 C 端语义：0 正常、1 禁用（注册写 0，登录时 status != 0 拒绝）。
 * 管理端列表/详情返回的是同一列，不能按「1 正常」展示，否则正常用户会被显示成禁用。
 */
const USER_STATUS = {
  0: { text: '正常', cls: 'is-on' },
  1: { text: '禁用', cls: 'is-off' }
}

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 0, label: '正常' },
  { value: 1, label: '禁用' }
]

const ROLE_OPTIONS = [
  { value: '', label: '全部角色' },
  { value: 0, label: '普通用户' },
  { value: 1, label: '管理员' }
]

// 订单状态码与订单页、看板保持一致；最近订单小表只读展示
const ORDER_STATUS = {
  10: { text: '待支付', cls: 'status-10' },
  20: { text: '待核销', cls: 'status-20' },
  30: { text: '已取消', cls: 'status-30' },
  40: { text: '已超时', cls: 'status-40' },
  50: { text: '异常', cls: 'status-50' },
  60: { text: '已核销', cls: 'status-60' },
  70: { text: '退款中', cls: 'status-70' },
  80: { text: '已退款', cls: 'status-80' }
}

const keywordInput = ref('')
const keyword = ref('')
const status = ref('')
const adminFilter = ref('')
// 关键词常驻在筛选条上；状态/角色收进折叠区，计数让收起时也知道有限制条件
const filtersOpen = ref(false)

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const error = ref('')
const updatingId = ref(null)
let loadSeq = 0

const drawer = ref(false)
const activeUserId = ref('')
const detail = ref(null)
const detailLoading = ref(false)
const detailError = ref('')
const actionError = ref('')
let detailSeq = 0

// 窄屏把 ID/手机号/昵称/状态压成一列，避免固定操作列把昵称和状态挡掉
const narrow = ref(false)
let narrowQuery = null
function syncNarrow(event) {
  narrow.value = event.matches
}

const isAdminRow = (u) => u?.isAdmin === true || u?.isAdmin === 1
const displayName = (u) => u?.nickname || u?.phoneMasked || (u?.userId != null ? '用户 #' + u.userId : '用户')

// 关键词常驻，所以只数折叠区里的两个筛选项
const activeFilterCount = computed(
  () => (status.value === '' ? 0 : 1) + (adminFilter.value === '' ? 0 : 1)
)
// 表格/抽屉统一到分钟：秒对判断「什么时候注册/下单」没有帮助
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')
const money = (v) => Number(v || 0).toFixed(2)
const amountText = (v) => (v == null || v === '' ? '—' : '¥' + money(v))
const countText = (v) => (v == null || v === '' ? '—' : v)

function statusText(value) {
  return USER_STATUS[value]?.text || (value == null ? '—' : value)
}

function statusCls(value) {
  return USER_STATUS[value]?.cls || ''
}

function orderStatusText(value) {
  return ORDER_STATUS[value]?.text || (value == null ? '—' : value)
}

function orderStatusCls(value) {
  return ORDER_STATUS[value]?.cls || ''
}

function currentParams() {
  return {
    keyword: keyword.value || undefined,
    status: status.value === '' ? undefined : status.value,
    admin: adminFilter.value === '' ? undefined : adminFilter.value,
    page: page.value,
    size: size.value
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.users(currentParams())
    if (seq !== loadSeq) return
    list.value = Array.isArray(res?.records) ? res.records : []
    total.value = Number(res?.total || 0)
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '用户加载失败')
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
  adminFilter.value = ''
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

async function loadDetail(id) {
  if (id == null || id === '') return
  const seq = ++detailSeq
  activeUserId.value = id
  detailError.value = ''
  actionError.value = ''
  detailLoading.value = true
  try {
    const d = await adminApi.userDetail(id)
    if (seq !== detailSeq) return
    // 连点不同用户时，迟到的旧响应不能覆盖新用户
    if (d?.userId != null && String(d.userId) !== String(id)) return
    detail.value = d || null
  } catch (e) {
    if (seq !== detailSeq) return
    detail.value = null
    detailError.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '用户详情加载失败')
  } finally {
    if (seq === detailSeq) detailLoading.value = false
  }
}

function openDetail(row) {
  if (row?.userId == null) return
  detail.value = null
  drawer.value = true
  loadDetail(row.userId)
}

function retryDetail() {
  if (activeUserId.value !== '' && activeUserId.value != null) loadDetail(activeUserId.value)
}

function closeDetail() {
  // 关掉后让仍在路上的详情请求失效
  detailSeq += 1
  detail.value = null
  detailError.value = ''
  actionError.value = ''
  detailLoading.value = false
  activeUserId.value = ''
}

async function toggleStatus(row) {
  if (!row?.userId || isAdminRow(row)) return
  // 0 正常 → 目标 1 禁用；1 禁用 → 目标 0 启用
  const target = row.status === 1 ? 0 : 1
  const action = target === 1 ? '禁用' : '启用'
  const name = displayName(row)
  try {
    await ElMessageBox.confirm(
      target === 1
        ? `禁用后「${name}」将无法登录和下单，已有订单不受影响。确定禁用？`
        : `启用后「${name}」可以重新登录和下单。确定启用？`,
      action + '用户',
      { confirmButtonText: '确定' + action, cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  if (updatingId.value !== null) return
  updatingId.value = row.userId
  actionError.value = ''
  try {
    await adminApi.updateUserStatus(row.userId, target)
    ElMessage.success('已' + action)
    await reloadAfterChange()
    if (drawer.value && String(activeUserId.value) === String(row.userId)) {
      await loadDetail(row.userId)
    }
  } catch (e) {
    const message = e?.message || (action + '失败，请稍后重试')
    // 可能已被其他管理员改动：列表和详情都回到真实状态
    await reloadAfterChange()
    if (drawer.value && String(activeUserId.value) === String(row.userId)) {
      await loadDetail(row.userId)
    }
    actionError.value = message
  } finally {
    updatingId.value = null
  }
}

const recentOrders = computed(() => (
  Array.isArray(detail.value?.recentOrders) ? detail.value.recentOrders : []
))

const statItems = computed(() => {
  const d = detail.value
  if (!d) return []
  return [
    { label: '已支付订单', value: countText(d.paidOrderCount) },
    { label: '退款订单', value: countText(d.refundOrderCount) },
    { label: '评价数', value: countText(d.reviewCount) },
    { label: '收藏数', value: countText(d.favoriteCount) }
  ]
})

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
        <h1 class="page-title">平台<span class="accent-text">用户</span></h1>
      </div>
      <p v-if="total" class="page-count" aria-label="用户总数">
        <strong>{{ total }}</strong><span>位用户</span>
      </p>
    </header>

    <div class="filters panel">
      <div class="filter-row">
        <el-input v-model="keywordInput" class="f-keyword" placeholder="手机号 / 昵称"
                  clearable @keyup.enter="search" />
        <button class="btn-primary filter-btn" @click="search">查询</button>
        <button class="btn-ghost filter-toggle" :aria-expanded="filtersOpen"
                aria-controls="user-filter-more" @click="filtersOpen = !filtersOpen">
          筛选<span v-if="activeFilterCount" class="filter-count">{{ activeFilterCount }}</span>
        </button>
        <div class="filter-actions">
          <button class="btn-text" @click="reset">重置</button>
          <button class="btn-text" @click="refresh">刷新</button>
        </div>
      </div>

      <div v-show="filtersOpen" id="user-filter-more" class="filter-row filter-more">
        <el-select v-model="status" class="f-status" placeholder="全部状态">
          <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                     :label="s.label" :value="s.value" />
        </el-select>
        <el-select v-model="adminFilter" class="f-role" placeholder="全部角色">
          <el-option v-for="r in ROLE_OPTIONS" :key="String(r.value)"
                     :label="r.label" :value="r.value" />
        </el-select>
      </div>
    </div>

    <p v-if="error && list.length" class="error-bar">
      <span>{{ error }}（列表为上一次结果）</span>
      <button class="btn-text" @click="load">重试</button>
    </p>

    <div v-if="error && !list.length && !loading" class="users-error panel">
      <span class="state-mark" aria-hidden="true"></span>
      <p class="users-error-title">用户加载失败</p>
      <p class="users-error-text">{{ error }}</p>
      <button class="btn-primary" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="没有符合条件的用户">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="用户" min-width="0">
            <template #default="{ row }">
              <div class="user-cell">
                <span class="user-cell-head">
                  <span class="nickname">{{ displayName(row) }}</span>
                  <span class="status-pill" :class="statusCls(row.status)">
                    {{ statusText(row.status) }}
                  </span>
                  <span v-if="isAdminRow(row)" class="status-pill is-admin">管理员</span>
                </span>
                <span class="user-cell-meta dim">{{ row.phoneMasked || '—' }} · #{{ row.userId }}</span>
                <span class="user-cell-meta dim">注册 {{ fmt(row.createdAt) }}</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="124">
            <template #default="{ row }">
              <button class="btn-text" @click="openDetail(row)">详情</button>
              <button v-if="!isAdminRow(row)" class="btn-text"
                      :class="{ danger: row.status !== 1 }"
                      :disabled="updatingId !== null" @click="toggleStatus(row)">
                {{ row.status === 1 ? '启用' : '禁用' }}
              </button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="手机号" width="140">
            <template #default="{ row }"><span class="mono">{{ row.phoneMasked || '—' }}</span></template>
          </el-table-column>

          <el-table-column label="用户" min-width="220">
            <template #default="{ row }">
              <div class="user-name">
                <span class="nickname">{{ row.nickname || '—' }}</span>
                <span class="user-id dim">#{{ row.userId }}</span>
                <span v-if="isAdminRow(row)" class="status-pill is-admin">管理员</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <span class="status-pill" :class="statusCls(row.status)">
                {{ statusText(row.status) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="注册时间" width="150">
            <template #default="{ row }"><span class="time">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="150" fixed="right">
            <template #default="{ row }">
              <button class="btn-text" @click="openDetail(row)">详情</button>
              <button v-if="!isAdminRow(row)" class="btn-text"
                      :class="{ danger: row.status !== 1 }"
                      :disabled="updatingId !== null" @click="toggleStatus(row)">
                {{ row.status === 1 ? '启用' : '禁用' }}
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

    <el-drawer v-model="drawer" :title="activeUserId ? '用户详情 · #' + activeUserId : '用户详情'"
               size="min(720px, 94vw)" class="admin-user-drawer" @closed="closeDetail">
      <div v-loading="detailLoading" class="drawer-body">
        <div v-if="detailError" class="detail-error">
          <p>{{ detailError }}</p>
          <button class="btn-ghost btn-sm" @click="retryDetail">重试</button>
        </div>

        <template v-else-if="detail">
          <div class="drawer-head">
            <strong class="drawer-name">{{ detail.nickname || '未设置昵称' }}</strong>
            <span class="status-pill" :class="statusCls(detail.status)">
              {{ statusText(detail.status) }}
            </span>
            <span v-if="isAdminRow(detail)" class="status-pill is-admin">管理员</span>
          </div>

          <div class="stat-grid">
            <div v-for="s in statItems" :key="s.label" class="stat-cell">
              <span class="stat-label">{{ s.label }}</span>
              <strong class="stat-value">{{ s.value }}</strong>
            </div>
          </div>

          <el-descriptions :column="1" border>
            <el-descriptions-item label="手机号">
              <span class="mono">{{ detail.phone || '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="注册时间">{{ fmt(detail.createdAt) }}</el-descriptions-item>
          </el-descriptions>

          <section class="recent-block">
            <h3>最近订单</h3>
            <div v-if="recentOrders.length" class="recent-table">
              <el-table :data="recentOrders" size="small" style="width:100%">
                <el-table-column label="订单号" min-width="160">
                  <template #default="{ row }"><span class="mono">{{ row.orderNo }}</span></template>
                </el-table-column>
                <el-table-column label="商家" min-width="110">
                  <template #default="{ row }">{{ row.merchantName || '—' }}</template>
                </el-table-column>
                <el-table-column label="套餐" min-width="130">
                  <template #default="{ row }">
                    <span class="recent-product">{{ row.productTitle || '—' }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="实付" width="90" align="right">
                  <template #default="{ row }"><span class="amount">{{ amountText(row.payAmount) }}</span></template>
                </el-table-column>
                <el-table-column label="状态" width="88">
                  <template #default="{ row }">
                    <span class="status-pill" :class="orderStatusCls(row.orderStatus)">
                      {{ orderStatusText(row.orderStatus) }}
                    </span>
                  </template>
                </el-table-column>
                <el-table-column label="支付时间" width="140">
                  <template #default="{ row }"><span class="time">{{ fmt(row.paidAt) }}</span></template>
                </el-table-column>
              </el-table>
            </div>
            <p v-else class="recent-empty">暂无最近订单</p>
          </section>

          <p v-if="actionError" class="action-error">{{ actionError }}</p>

          <div class="drawer-actions">
            <button v-if="!isAdminRow(detail)" class="btn-ghost" :class="{ 'is-danger': detail.status !== 1 }"
                    :disabled="updatingId !== null" @click="toggleStatus(detail)">
              {{ detail.status === 1 ? '启用用户' : '禁用用户' }}
            </button>
            <span v-else class="dim">管理员账号不能在这里禁用。</span>
          </div>
        </template>

        <div v-else-if="!detailLoading" class="detail-empty">
          <span class="state-mark" aria-hidden="true"></span>
          <p>暂无用户详情</p>
        </div>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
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
.f-role { flex: 0 0 150px; width: 150px; }
.filter-actions {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
  flex: 0 0 auto;
  flex-wrap: wrap;
}
.filter-actions .btn-text { font-size: 14px; }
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
.filter-more {
  padding-top: 12px;
  border-top: 1px solid var(--line);
}

/* ---------- 表格 ---------- */
.table-wrap { overflow-x: auto; }
.table-wrap .btn-ghost { white-space: nowrap; }
.table-wrap .btn-text + .btn-text { margin-left: 8px; }
.table-wrap .btn-text.danger { color: var(--danger); }
.table-wrap .btn-text[disabled] { opacity: .4; cursor: not-allowed; }
.mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 13px;
  letter-spacing: .02em;
  color: var(--ink-soft);
  white-space: nowrap;
}
.nickname {
  font-family: var(--font-display);
  font-size: 15px;
  letter-spacing: .01em;
}
.user-name {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.user-name .nickname {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.user-id { flex: 0 0 auto; }
.time { font-variant-numeric: tabular-nums; white-space: nowrap; color: var(--ink-soft); }

/* 窄屏用户卡：昵称/状态、手机号/ID、注册时间压成一列 */
.user-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 4px 0;
}
.user-cell-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.user-cell-meta { font-size: 12px; line-height: 1.5; }
/* 正常＝默认态，不着色；只有异常（禁用）才上黑底白字 */
.status-pill.is-on {
  padding: 3px 0;
  border-color: transparent;
  background: transparent;
  color: var(--ink-soft);
  font-weight: 600;
}
.status-pill.is-off {
  background: var(--ink);
  color: #fff;
  border-color: var(--ink);
}
.status-pill.is-admin {
  background: var(--ink);
  color: var(--lime);
  border-color: var(--ink);
}
.btn-ghost.is-danger { color: var(--danger); border-color: var(--danger); }
.btn-ghost.is-danger:hover { background: var(--danger); color: #fff; }
.btn-ghost[disabled] { opacity: .4; cursor: not-allowed; }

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
.users-error { padding: 48px 24px; text-align: center; }
.users-error-title { margin: 20px 0 0; font-size: 20px; letter-spacing: .02em; }
.users-error-text { margin: 8px 0 20px; font-size: 14px; color: var(--ink-mute); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* ---------- 详情抽屉 ---------- */
.drawer-body { min-height: 220px; }
.drawer-head {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.drawer-name {
  font-family: var(--font-display);
  font-size: 24px;
  font-weight: 700;
  letter-spacing: .01em;
}
.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin: 0 0 24px;
}
.stat-cell {
  min-width: 0;
  padding: 16px;
  border: 2px solid var(--ink);
  background: #fff;
}
.stat-label {
  display: block;
  font-size: 12px;
  letter-spacing: .06em;
  color: var(--ink-mute);
  white-space: nowrap;
}
.stat-value {
  display: block;
  margin-top: 8px;
  font-family: var(--font-sans);
  font-size: 28px;
  font-weight: 800;
  line-height: 1.1;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
}
.drawer-body :deep(.el-descriptions__label) {
  width: 96px;
  color: var(--ink-mute) !important;
  font-weight: 600;
}
.drawer-body :deep(.el-descriptions__content) {
  color: var(--ink) !important;
  font-size: 14px;
}
.drawer-body :deep(.el-descriptions__cell) { border-color: var(--line) !important; }

.recent-block { margin-top: 24px; }
.recent-block h3 {
  margin: 0 0 12px;
  font-size: 16px;
  font-weight: 700;
  letter-spacing: .02em;
}
.recent-table { border: 2px solid var(--ink); overflow: hidden; }
.recent-product {
  display: block;
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.amount {
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
/* 空态只留一行安静小字，不再用标记 + 居中占掉半屏 */
.recent-empty {
  margin: 0;
  padding: 20px 0;
  border: 1px dashed var(--line-2);
  font-size: 13px;
  letter-spacing: .02em;
  text-align: center;
  color: var(--ink-mute);
}
.action-error {
  margin: 16px 0 0;
  padding: 12px 16px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 13px;
  line-height: 1.6;
  color: var(--danger);
}
.drawer-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 24px;
  padding-top: 16px;
  border-top: 2px solid var(--ink);
}
.detail-error { padding: 40px 0; text-align: center; }
.detail-error p { margin: 0 0 16px; font-size: 14px; color: var(--danger); }
.detail-empty { padding: 48px 0; text-align: center; }
.detail-empty p { margin: 16px 0 0; font-size: 13px; letter-spacing: .04em; color: var(--ink-mute); }

/* ---------- 响应式 ---------- */
@media (max-width: 900px) {
  .f-keyword { flex: 1 1 100%; max-width: none; }
  .f-status, .f-role { flex: 1 1 100%; width: 100%; }
  .filter-actions { margin-left: 0; }
  .filter-btn,
  .filter-toggle { flex: 1 1 0; padding: 0 12px; }
  .page-head { align-items: flex-start; gap: 16px; padding-top: 0; }
  .page-count { padding-left: 0; border-left: 0; }
}
@media (max-width: 560px) {
  .stat-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>

<!-- 抽屉被 teleport 到 body，根节点样式不能走 scoped -->
<style>
.admin-user-drawer { background: #fff; }
.admin-user-drawer .el-drawer__header {
  margin: 0;
  padding: 20px 24px;
  border-bottom: 2px solid var(--ink);
}
.admin-user-drawer .el-drawer__title {
  font-family: var(--font-display);
  font-size: 22px;
  font-weight: 700;
  color: var(--ink);
}
.admin-user-drawer .el-drawer__close-btn,
.admin-user-drawer .el-drawer__headerbtn { color: var(--ink); }
.admin-user-drawer .el-drawer__body { padding: 24px; }
</style>
