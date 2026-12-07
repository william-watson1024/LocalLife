<script setup>
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const TABS = [
  { value: 4, label: '需人工' },
  { value: 0, label: '待退款' },
  { value: 3, label: '退款中' },
  { value: 2, label: '失败' },
  { value: 1, label: '已完成' },
  { value: 5, label: '已确认退款' }
]

const REASON = {
  ORDER_CLOSED: '关单后到账',
  DUPLICATE_PAY: '重复支付',
  USER_CANCEL: '用户申请'
}

const status = ref(4)
const list = ref([])
const loading = ref(true)
const page = ref(1)
const size = ref(20)
const total = ref(0)
let loadSeq = 0

async function load() {
  const seq = ++loadSeq
  loading.value = true
  try {
    const res = await api.refunds({ status: status.value, page: page.value, size: size.value })
    // 切 tab / 翻页很快时，只让最后一次请求的结果落地
    if (seq !== loadSeq) return
    list.value = res.records
    total.value = res.total
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function pick(value) {
  status.value = value
  page.value = 1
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

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

/**
 * 人工处理：二次确认后调用 resolve，语义是「确认已线下退款」。
 * 后端会把订单 70→80、回补库存/券并把退款单标记为 5（已确认）；
 * 重复点击/别人已经处理过会返回业务错误，这里统一提示后刷新列表。
 */
async function resolve(row) {
  try {
    await ElMessageBox.confirm(
      `确认订单 ${row.orderNo}（¥${row.amount}）已完成线下退款？`
        + '确认已线下退款，将回补库存/券并关闭订单（订单 70→80、退款单标记已处理），此操作不可撤销。',
      '确认已线下退款',
      { confirmButtonText: '确认已退款', cancelButtonText: '再想想', type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await api.resolveRefund(row.orderNo)
    ElMessage.success('已确认线下退款，库存/券已回补，订单已关闭')
    await load()
  } catch { /* 请求层已提示 */ }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <header class="page-head">
      <p class="eyebrow">退款单<template v-if="total"> · {{ total }} 笔</template></p>
      <h1 class="page-title">退款<span class="accent-text">处理</span></h1>
      <p class="page-sub">
        渠道多次查询无结论的单会落到「需人工」；线下退款完成后在这里确认，系统会回补库存/券并关闭订单。
      </p>
    </header>

    <div class="tabs-bar">
      <button v-for="t in TABS" :key="t.value" type="button" class="chip"
              :class="{ 'chip-plain': status !== t.value }"
              @click="pick(t.value)">{{ t.label }}</button>
      <button class="btn-ghost tabs-refresh" @click="load">刷新</button>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="这个状态没有退款单">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="订单号" min-width="186" show-overflow-tooltip>
            <template #default="{ row }"><span class="order-no">{{ row.orderNo }}</span></template>
          </el-table-column>
          <el-table-column label="金额" width="110" align="right">
            <template #default="{ row }">
              <span class="num">¥{{ row.amount }}</span>
            </template>
          </el-table-column>
          <el-table-column label="原因" width="120">
            <template #default="{ row }">{{ REASON[row.reason] || row.reason }}</template>
          </el-table-column>
          <el-table-column label="失败原因" min-width="202">
            <template #default="{ row }">
              <span class="dim">{{ row.lastError || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="尝试 / 查询" width="112" align="right">
            <template #default="{ row }">{{ row.retryCount }} / {{ row.queryCount }}</template>
          </el-table-column>
          <el-table-column label="结算失败" width="96" align="right">
            <template #default="{ row }">{{ row.settleFailCount ?? 0 }}</template>
          </el-table-column>
          <el-table-column label="更新时间" width="168">
            <template #default="{ row }"><span class="dim">{{ fmt(row.updatedAt) }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="128" fixed="right">
            <template #default="{ row }">
              <!-- 只有「需人工」tab 才需要人工处理入口，其他状态不显示 -->
              <button v-if="status === 4" class="btn-ghost btn-sm" @click="resolve(row)">
                确认已退款
              </button>
              <span v-else class="dim">—</span>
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

.tabs-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 20px;
}
.tabs-bar .chip {
  font-family: var(--font-sans);
  font-size: 14px;
  cursor: pointer;
}
.tabs-refresh { margin-left: auto; }
.tabs-refresh:hover { background: var(--lime); }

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
.num {
  font-weight: 800;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.order-no {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 13px;
  color: var(--ink-mute);
}
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

@media (max-width: 760px) {
  .tabs-refresh { margin-left: 0; width: 100%; }
}
/* 窄屏下操作列不再吸边：固定列会盖住大半屏，订单号被截断 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
}
</style>
