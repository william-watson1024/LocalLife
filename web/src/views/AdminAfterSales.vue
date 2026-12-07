<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { adminApi } from '../api'
import PageState from '../components/PageState.vue'

/**
 * 售后工单状态：0 待处理 / 1 处理中 / 2 已解决 / 3 已关闭。
 * 这里只维护工单本身的状态和回复，订单状态、退款状态仍由退款流程负责。
 * 色阶统一走共享 .status-pill：status-10 荧光绿＝待办，status-20 黑底＝已解决，
 * status-30 灰字＝已关闭，留白＝处理中。
 */
const TICKET_STATUS = {
  0: { text: '待处理', cls: 'status-10' },
  1: { text: '处理中', cls: '' },
  2: { text: '已解决', cls: 'status-20' },
  3: { text: '已关闭', cls: 'status-30' }
}

const TICKET_TYPE = {
  REFUND: '退款问题',
  OTHER: '其他'
}

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  ...Object.keys(TICKET_STATUS).map((key) => ({
    value: Number(key),
    label: TICKET_STATUS[key].text
  }))
]

// 处理表单只允许 0-3，不带「全部」空值
const FORM_STATUS_OPTIONS = Object.keys(TICKET_STATUS).map((key) => ({
  value: Number(key),
  label: TICKET_STATUS[key].text
}))

const status = ref('')
const keywordInput = ref('')
const keyword = ref('')

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const error = ref('')
let loadSeq = 0

const drawer = ref(false)
const activeTicketNo = ref('')
const detail = ref(null)
const detailLoading = ref(false)
const detailError = ref('')
const form = ref({ status: 0, adminReply: '' })
const saving = ref(false)
const saveError = ref('')
let detailSeq = 0

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

function statusText(value) {
  return TICKET_STATUS[value]?.text || (value == null ? '—' : value)
}

function statusCls(value) {
  return TICKET_STATUS[value]?.cls || ''
}

function typeText(value) {
  return value ? (TICKET_TYPE[value] || value) : '—'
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
    const res = await adminApi.afterSaleTickets(currentParams())
    if (seq !== loadSeq) return
    list.value = Array.isArray(res?.records) ? res.records : []
    total.value = Number(res?.total || 0)
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '售后工单加载失败')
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
  status.value = ''
  keywordInput.value = ''
  keyword.value = ''
  page.value = 1
  load()
}

function refresh() {
  load()
}

/** 状态筛选下最后一行被处理成其它状态后，当前页可能越界，回退一页再拉 */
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

function syncForm(d) {
  form.value = {
    status: d?.status == null ? 0 : Number(d.status),
    adminReply: d?.adminReply || ''
  }
}

async function loadDetail(ticketNo) {
  if (!ticketNo) return
  const seq = ++detailSeq
  activeTicketNo.value = ticketNo
  detailError.value = ''
  saveError.value = ''
  detailLoading.value = true
  try {
    const d = await adminApi.afterSaleTicket(ticketNo)
    if (seq !== detailSeq) return
    // 连点不同工单时，迟到的旧响应不能覆盖新工单
    if (d?.ticketNo && d.ticketNo !== ticketNo) return
    detail.value = d || null
    syncForm(d)
  } catch (e) {
    if (seq !== detailSeq) return
    detail.value = null
    detailError.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '工单详情加载失败')
  } finally {
    if (seq === detailSeq) detailLoading.value = false
  }
}

function openDetail(row) {
  if (!row?.ticketNo) return
  detail.value = null
  saveError.value = ''
  drawer.value = true
  loadDetail(row.ticketNo)
}

function retryDetail() {
  if (activeTicketNo.value) loadDetail(activeTicketNo.value)
}

function closeDetail() {
  // 关掉后让仍在路上的详情请求失效
  detailSeq += 1
  detail.value = null
  detailError.value = ''
  saveError.value = ''
  detailLoading.value = false
  activeTicketNo.value = ''
}

/**
 * 保存处理结果：只 PATCH 工单状态和回复，不触碰订单/退款。
 * 后端返回更新后的详情，直接用它刷新抽屉；同时重拉列表让行状态同步。
 */
async function save() {
  const ticketNo = activeTicketNo.value
  if (!ticketNo || saving.value) return
  const adminReply = (form.value.adminReply || '').trim()
  if (adminReply.length > 1000) {
    saveError.value = '回复内容不能超过 1000 字'
    return
  }

  saving.value = true
  saveError.value = ''
  try {
    const updated = await adminApi.updateAfterSaleTicket(ticketNo, {
      status: form.value.status,
      adminReply
    })
    if (drawer.value && activeTicketNo.value === ticketNo) {
      if (updated && (updated.ticketNo == null || updated.ticketNo === ticketNo)) {
        detail.value = { ...detail.value, ...updated }
        syncForm(detail.value)
      } else {
        await loadDetail(ticketNo)
      }
    }
    ElMessage.success('工单已更新')
    await reloadAfterChange()
  } catch (e) {
    // 请求层已弹全局提示；抽屉里再保留一份，避免关掉 toast 后看不到原因
    saveError.value = e?.message || '保存失败，请稍后重试'
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <header class="page-head">
      <p class="eyebrow">售后工单<template v-if="total"> · {{ total }} 条</template></p>
      <h1 class="page-title">平台<span class="accent-text">售后工单</span></h1>
      <p class="page-sub">
        查看用户提交的退款问题、其他诉求，更新工单状态并回复用户；这里只处理工单，不会改变订单或退款状态。
      </p>
    </header>

    <div class="filters panel">
      <el-select v-model="status" class="f-status" placeholder="全部状态">
        <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>

      <el-input v-model="keywordInput" class="f-keyword"
                placeholder="工单号 / 订单号 / 原因" clearable @keyup.enter="search" />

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

    <div v-if="error && !list.length && !loading" class="tickets-error panel">
      <p class="tickets-error-title">售后工单加载失败</p>
      <p class="tickets-error-text">{{ error }}</p>
      <button class="btn-primary" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="暂无售后工单">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="工单号" min-width="170" show-overflow-tooltip>
            <template #default="{ row }"><span class="mono">{{ row.ticketNo }}</span></template>
          </el-table-column>

          <el-table-column label="用户" min-width="100">
            <template #default="{ row }">
              <div>{{ row.userNickname || '—' }}</div>
              <div v-if="row.userId != null" class="dim">#{{ row.userId }}</div>
            </template>
          </el-table-column>

          <el-table-column label="订单号" min-width="165" show-overflow-tooltip>
            <template #default="{ row }"><span class="mono">{{ row.orderNo || '—' }}</span></template>
          </el-table-column>

          <el-table-column label="商家" min-width="110" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="merchant-name">{{ row.merchantName || '—' }}</div>
              <div v-if="row.merchantId != null" class="dim">#{{ row.merchantId }}</div>
            </template>
          </el-table-column>

          <el-table-column label="类型" width="86">
            <template #default="{ row }">
              <span class="type-tag" :class="{ 'is-refund': row.type === 'REFUND' }">
                {{ typeText(row.type) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="原因" min-width="150" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="reason">{{ row.reason || '—' }}</span>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="94">
            <template #default="{ row }">
              <span class="status-pill" :class="statusCls(row.status)">
                {{ statusText(row.status) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="创建时间" width="158">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="76" fixed="right">
            <template #default="{ row }">
              <button class="btn-ghost btn-sm" @click="openDetail(row)">详情</button>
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

    <el-drawer v-model="drawer" :title="activeTicketNo ? '工单详情 · ' + activeTicketNo : '工单详情'"
               size="min(560px, 94vw)" @closed="closeDetail">
      <div v-loading="detailLoading" class="drawer-body">
        <div v-if="detailError" class="detail-error">
          <p>{{ detailError }}</p>
          <button class="btn-ghost btn-sm" @click="retryDetail">重试</button>
        </div>

        <template v-else-if="detail">
          <div class="drawer-head">
            <span class="ticket-no">{{ detail.ticketNo }}</span>
            <span class="status-pill" :class="statusCls(detail.status)">
              {{ statusText(detail.status) }}
            </span>
            <span class="type-tag" :class="{ 'is-refund': detail.type === 'REFUND' }">
              {{ typeText(detail.type) }}
            </span>
          </div>

          <el-descriptions :column="1" border>
            <el-descriptions-item label="订单号">
              <span class="mono">{{ detail.orderNo || '—' }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="用户">
              {{ detail.userNickname || '—' }}
              <span v-if="detail.userId != null" class="dim">· #{{ detail.userId }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="商家">
              {{ detail.merchantName || '—' }}
              <span v-if="detail.merchantId != null" class="dim">· #{{ detail.merchantId }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="管理员">
              {{ detail.adminName || (detail.adminId != null ? '#' + detail.adminId : '未处理') }}
            </el-descriptions-item>
            <el-descriptions-item label="创建时间">{{ fmt(detail.createdAt) }}</el-descriptions-item>
            <el-descriptions-item label="更新时间">{{ fmt(detail.updatedAt) }}</el-descriptions-item>
          </el-descriptions>

          <section class="detail-block">
            <h3>用户诉求</h3>
            <p class="reason-full">{{ detail.reason || '—' }}</p>
          </section>

          <section class="detail-block">
            <h3>处理回复</h3>
            <template v-if="detail.adminReply">
              <p class="reply-full">{{ detail.adminReply }}</p>
              <p class="reply-time">回复时间 {{ fmt(detail.updatedAt) }}</p>
            </template>
            <p v-else class="empty-text">还没有回复记录</p>
          </section>

          <section class="process-block">
            <h3>处理工单</h3>
            <el-form label-position="top">
              <el-form-item label="工单状态">
                <el-select v-model="form.status" style="width:100%">
                  <el-option v-for="s in FORM_STATUS_OPTIONS" :key="String(s.value)"
                             :label="s.label" :value="s.value" />
                </el-select>
              </el-form-item>
              <el-form-item label="回复内容（选填）">
                <el-input v-model="form.adminReply" type="textarea" :rows="4"
                          maxlength="1000" show-word-limit
                          placeholder="填写给用户的处理说明，最多 1000 字" />
              </el-form-item>
            </el-form>

            <p v-if="saveError" class="action-error">{{ saveError }}</p>

            <div class="process-actions">
              <button class="btn-primary" :disabled="saving" @click="save">
                {{ saving ? '保存中…' : '保存处理' }}
              </button>
              <span class="dim">只更新工单状态和回复，不会改变订单或退款状态。</span>
            </div>
          </section>
        </template>

        <div v-else-if="!detailLoading" class="detail-empty">
          <span class="detail-empty-mark" aria-hidden="true"></span>
          <p>暂无工单详情</p>
        </div>
      </div>
    </el-drawer>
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
.f-status { flex: 0 0 148px; width: 148px; }
.f-keyword { flex: 1 1 250px; max-width: 420px; }
.filter-actions {
  display: flex;
  align-items: stretch;
  gap: 8px;
  margin-left: auto;
  flex: 0 0 auto;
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
.mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 13px;
  color: var(--ink-soft);
  white-space: nowrap;
}
.merchant-name {
  font-family: var(--font-display);
  font-size: 15px;
  font-weight: 700;
  line-height: 1.5;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.type-tag {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-mute);
  white-space: nowrap;
}
.type-tag.is-refund { color: var(--ink); }
.reason {
  display: block;
  max-width: 260px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--ink-soft);
}
.error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 0 16px;
  padding: 8px 16px;
  border: 1.5px solid var(--danger);
  background: #fff;
  font-size: 14px;
  color: var(--danger);
}
.tickets-error { padding: 48px 28px; text-align: center; }
.tickets-error-title { margin: 0; font-size: 22px; }
.tickets-error-text { margin: 8px 0 20px; font-size: 14px; color: var(--ink-mute); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* ---------- 详情抽屉 ---------- */
.drawer-body { min-height: 220px; }
.drawer-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.ticket-no {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 15px;
  color: var(--ink);
  word-break: break-all;
}
.detail-block {
  margin-top: 20px;
  padding: 16px 20px;
  border: 2px solid var(--ink);
  background: #fff;
}
.detail-block h3,
.process-block h3 {
  margin: 0 0 8px;
  font-size: 16px;
}
.reason-full,
.reply-full {
  margin: 0;
  font-size: 14px;
  line-height: 1.85;
  color: var(--ink-soft);
  white-space: pre-wrap;
  word-break: break-word;
}
.reply-full { color: var(--ink); }
.reply-time {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--ink-mute);
}
.empty-text { margin: 0; font-size: 14px; color: var(--ink-mute); }
.process-block {
  margin-top: 20px;
  padding-top: 20px;
  border-top: 2px solid var(--ink);
}
/* 抽屉里的表单控件也用方角黑描边，和筛选区同一种语言 */
.process-block :deep(.el-input__wrapper),
.process-block :deep(.el-select__wrapper),
.process-block :deep(.el-textarea__inner) {
  border-radius: 0;
  background: #fff !important;
  box-shadow: inset 0 0 0 2px var(--ink) !important;
}
.process-block :deep(.el-input__wrapper.is-focus),
.process-block :deep(.el-select__wrapper.is-focused),
.process-block :deep(.el-textarea__inner:focus) {
  box-shadow: inset 0 0 0 2px var(--ink), 0 0 0 3px var(--lime) !important;
}
.process-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 4px;
}
.action-error {
  margin: 0 0 16px;
  padding: 8px 12px;
  border: 1.5px solid var(--danger);
  background: #fff;
  font-size: 14px;
  color: var(--danger);
}
.detail-error { padding: 36px 0; text-align: center; }
.detail-error p { margin: 0 0 16px; font-size: 14px; color: var(--danger); }
.detail-empty { padding: 48px 0; text-align: center; }
.detail-empty-mark {
  display: block;
  width: 14px;
  height: 14px;
  margin: 0 auto;
  border: 1.5px solid var(--ink);
  transform: rotate(45deg);
}
.detail-empty p {
  margin: 16px 0 0;
  font-size: 14px;
  color: var(--ink-mute);
}

@media (max-width: 900px) {
  .f-status, .f-keyword { flex: 1 1 100%; width: 100%; max-width: none; }
  .filter-actions {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 8px;
    margin-left: 0;
    width: 100%;
  }
  .filter-actions .btn-primary,
  .filter-actions .btn-ghost { width: 100%; padding: 0 8px; }
}
/* 窄屏下操作列不再吸边：固定列会盖住大半屏，工单号被截断 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
}
</style>
