<script setup>
import { computed, onMounted, ref } from 'vue'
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

const isAdminRow = (u) => u?.isAdmin === true || u?.isAdmin === 1
const displayName = (u) => u?.nickname || u?.phoneMasked || (u?.userId != null ? '用户 #' + u.userId : '用户')
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')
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

onMounted(load)
</script>

<template>
  <div class="page">
    <section class="head">
      <p class="eyebrow">Admin</p>
      <h1 class="hero-title" style="font-size:clamp(28px,4vw,42px);margin-top:14px">
        平台<span class="gold-text">用户</span>
      </h1>
      <p class="hero-sub">
        查看用户资料与消费概览；禁用后该用户无法登录和下单，管理员账号只读。
      </p>
    </section>

    <div class="filters panel">
      <el-input v-model="keywordInput" class="f-keyword" placeholder="手机号 / 昵称"
                clearable @keyup.enter="search" />

      <el-select v-model="status" class="f-status" placeholder="全部状态">
        <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>

      <el-select v-model="adminFilter" class="f-role" placeholder="全部角色">
        <el-option v-for="r in ROLE_OPTIONS" :key="String(r.value)"
                   :label="r.label" :value="r.value" />
      </el-select>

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

    <div v-if="error && !list.length && !loading" class="users-error panel">
      <p class="users-error-title">用户加载失败</p>
      <p class="users-error-text">{{ error }}</p>
      <button class="btn-gold" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="没有符合条件的用户">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="ID" width="80">
            <template #default="{ row }"><span class="mono">#{{ row.userId }}</span></template>
          </el-table-column>

          <el-table-column label="手机号" width="140">
            <template #default="{ row }"><span class="mono">{{ row.phoneMasked || '—' }}</span></template>
          </el-table-column>

          <el-table-column label="昵称" min-width="140">
            <template #default="{ row }">
              <span class="nickname">{{ row.nickname || '—' }}</span>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <span class="status-pill" :class="statusCls(row.status)">
                {{ statusText(row.status) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="角色" width="110">
            <template #default="{ row }">
              <span v-if="isAdminRow(row)" class="status-pill is-admin">管理员</span>
              <span v-else class="dim">普通用户</span>
            </template>
          </el-table-column>

          <el-table-column label="注册时间" width="170">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="150" fixed="right">
            <template #default="{ row }">
              <button class="btn-ghost btn-sm" @click="openDetail(row)">详情</button>
              <button v-if="!isAdminRow(row)" class="btn-ghost btn-sm"
                      :class="{ 'is-danger': row.status !== 1 }"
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
               size="min(720px, 94vw)" @closed="closeDetail">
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
            <span v-else class="dim">普通用户</span>
          </div>

          <div class="stat-grid">
            <div v-for="s in statItems" :key="s.label" class="stat-cell">
              <span class="stat-label">{{ s.label }}</span>
              <strong class="stat-value">{{ s.value }}</strong>
            </div>
          </div>

          <el-descriptions :column="1" border>
            <el-descriptions-item label="用户 ID">#{{ detail.userId }}</el-descriptions-item>
            <el-descriptions-item label="手机号">
              <span class="mono">{{ detail.phone || '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="昵称">{{ detail.nickname || '—' }}</el-descriptions-item>
            <el-descriptions-item label="状态">
              <span class="status-pill" :class="statusCls(detail.status)">
                {{ statusText(detail.status) }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="角色">
              {{ isAdminRow(detail) ? '管理员' : '普通用户' }}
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
                <el-table-column label="实付" width="85">
                  <template #default="{ row }"><span class="amount">{{ amountText(row.payAmount) }}</span></template>
                </el-table-column>
                <el-table-column label="状态" width="85">
                  <template #default="{ row }">
                    <span class="status-pill" :class="orderStatusCls(row.orderStatus)">
                      {{ orderStatusText(row.orderStatus) }}
                    </span>
                  </template>
                </el-table-column>
                <el-table-column label="支付时间" width="160">
                  <template #default="{ row }"><span class="dim">{{ fmt(row.paidAt) }}</span></template>
                </el-table-column>
              </el-table>
            </div>
            <div v-else class="recent-empty">
              <span>◇</span>
              <p>暂无最近订单</p>
            </div>
          </section>

          <p v-if="actionError" class="action-error">{{ actionError }}</p>

          <div class="drawer-actions">
            <template v-if="!isAdminRow(detail)">
              <button class="btn-ghost" :class="{ 'is-danger': detail.status !== 1 }"
                      :disabled="updatingId !== null" @click="toggleStatus(detail)">
                {{ detail.status === 1 ? '启用用户' : '禁用用户' }}
              </button>
              <span class="dim">禁用后该用户无法登录和下单，已有订单不受影响。</span>
            </template>
            <span v-else class="dim">管理员账号不能在这里禁用。</span>
          </div>
        </template>

        <div v-else-if="!detailLoading" class="detail-empty">
          <span>◇</span>
          <p>暂无用户详情</p>
        </div>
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
.f-keyword { flex: 0 0 220px; width: 220px; }
.f-status { flex: 0 0 130px; width: 130px; }
.f-role { flex: 0 0 150px; width: 150px; }
.filter-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-left: auto;
  flex: 0 0 auto;
  flex-wrap: wrap;
}
.table-wrap { overflow-x: auto; }
.table-wrap .btn-ghost { white-space: nowrap; }
.table-wrap .btn-ghost + .btn-ghost { margin-left: 8px; }
.mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--text-2);
  white-space: nowrap;
}
.nickname {
  font-family: var(--font-serif);
  font-size: 14px;
  letter-spacing: .02em;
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
.status-pill.is-admin {
  color: var(--gold-4);
  background: rgba(217, 182, 78, .08);
  border-color: rgba(217, 182, 78, .28);
}
.btn-ghost.is-danger { color: var(--danger); border-color: rgba(217, 83, 79, .35); }
.btn-ghost.is-danger:hover { background: rgba(217, 83, 79, .08); border-color: var(--danger); }
.btn-ghost[disabled] { opacity: .4; cursor: not-allowed; }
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
.users-error { padding: 44px 28px; text-align: center; }
.users-error-title {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 20px;
  letter-spacing: .06em;
}
.users-error-text { margin: 10px 0 20px; font-size: 12.5px; color: var(--text-3); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* ---------- 详情抽屉 ---------- */
.drawer-body { min-height: 220px; }
.drawer-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}
.drawer-name {
  font-family: var(--font-serif);
  font-size: 22px;
  letter-spacing: .04em;
}
.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin: 0 0 18px;
}
.stat-cell {
  padding: 12px 14px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: rgba(255, 255, 255, .02);
}
.stat-label {
  display: block;
  font-size: 10.5px;
  letter-spacing: .1em;
  color: var(--text-3);
  white-space: nowrap;
}
.stat-value {
  display: block;
  margin-top: 8px;
  font-family: var(--font-serif);
  font-size: 22px;
  line-height: 1.1;
  color: var(--gold-4);
}
.recent-block { margin-top: 20px; }
.recent-block h3 {
  margin: 0 0 10px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .12em;
  color: var(--text-2);
}
.recent-table { border: 1px solid var(--line); border-radius: var(--r-md); overflow: hidden; }
.recent-product {
  display: block;
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.amount { font-family: var(--font-serif); color: var(--gold-4); white-space: nowrap; }
.recent-empty { padding: 26px 0; text-align: center; }
.recent-empty span { font-size: 24px; opacity: .35; }
.recent-empty p { margin: 8px 0 0; font-size: 11.5px; letter-spacing: .14em; color: var(--text-3); }
.action-error {
  margin: 14px 0 0;
  padding: 9px 12px;
  border: 1px solid rgba(217, 83, 79, .32);
  border-radius: var(--r-sm);
  background: rgba(217, 83, 79, .07);
  font-size: 12px;
  color: #e6a5a3;
}
.drawer-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px solid var(--line);
}
.detail-error { padding: 36px 0; text-align: center; }
.detail-error p { margin: 0 0 14px; font-size: 12.5px; color: #e6a5a3; }
.detail-empty { padding: 46px 0; text-align: center; }
.detail-empty span { font-size: 30px; opacity: .35; }
.detail-empty p { margin: 12px 0 0; font-size: 11.5px; letter-spacing: .16em; color: var(--text-3); }

@media (max-width: 900px) {
  .f-keyword, .f-status, .f-role { flex: 1 1 100%; width: 100%; }
  .filter-actions { flex: 1 1 100%; margin-left: 0; width: 100%; }
  .filter-actions .btn-gold, .filter-actions .btn-ghost { flex: 1; }
}
@media (max-width: 560px) {
  .stat-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
