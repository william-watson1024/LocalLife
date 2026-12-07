<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const route = useRoute()
const router = useRouter()
const taskId = route.params.id

const detail = ref(null)
const loading = ref(true)
const loadError = ref('')

const failures = ref([])
const failureTotal = ref(0)
const failureSize = ref(20)
const failureStatus = ref(0)
const failureLoading = ref(false)
const failureCursors = ref([null])
const failureIndex = ref(0)
const failureHasMore = ref(false)
const failureNextCursor = ref(null)
let failureSeq = 0
const failurePageCount = computed(() => {
  if (!failureTotal.value) return 1
  return Math.max(1, Math.ceil(failureTotal.value / failureSize.value))
})
const FAIL_STATUS_OPTIONS = [
  { value: 0, label: '待处理' },
  { value: 1, label: '已解决' },
  { value: '', label: '全部' }
]

const TASK_STATUS = {
  0: '待执行', 1: '执行中', 2: '已中断', 3: '成功',
  4: '部分成功', 5: '失败', 6: '已取消', 7: '解析中'
}

const emptyText = computed(() => {
  const task = detail.value?.task
  if (!task) return '没有失败记录'
  if (failureStatus.value === 1) return '没有已解决的失败记录'
  if (failureStatus.value === 0) {
    if ((task.failedCount || 0) === 0) {
      return (task.invalidRows || 0) > 0
        ? '该任务只有格式错误行，没有用户级失败记录'
        : '该任务在解析/校验阶段失败，没有用户级失败记录'
    }
    if ((detail.value?.openFailCount || 0) === 0
      && (detail.value?.resolvedFailCount || 0) === 0) {
      return '该任务没有失败明细记录'
    }
    return '没有待处理的失败记录'
  }
  return '没有失败记录'
})

async function loadDetail() {
  loading.value = true
  loadError.value = ''
  try {
    detail.value = await api.adminCouponTask(taskId)
  } catch (e) {
    loadError.value = e?.message || '加载失败'
  } finally {
    loading.value = false
  }
}

async function loadFailures(cursor = null) {
  const seq = ++failureSeq
  failureLoading.value = true
  try {
    const res = await api.adminCouponTaskFailuresCursor(taskId, {
      status: failureStatus.value === '' ? undefined : failureStatus.value,
      size: failureSize.value,
      cursor: cursor || undefined
    })
    if (seq !== failureSeq) return
    failures.value = res.records
    failureHasMore.value = res.hasMore
    failureNextCursor.value = res.nextCursor
    if (res.total !== null && res.total !== undefined) failureTotal.value = res.total
  } finally {
    if (seq === failureSeq) failureLoading.value = false
  }
}

function resetFailures() {
  failureCursors.value = [null]
  failureIndex.value = 0
  failureTotal.value = 0
  failureHasMore.value = false
  failureNextCursor.value = null
  failures.value = []
  loadFailures(null)
}

function pickStatus(value) {
  if (failureStatus.value === value) return
  failureStatus.value = value
  resetFailures()
}

function onFailureSize() {
  resetFailures()
}

function nextFailurePage() {
  if (!failureHasMore.value || !failureNextCursor.value) return
  failureCursors.value = failureCursors.value.slice(0, failureIndex.value + 1)
  failureCursors.value.push(failureNextCursor.value)
  failureIndex.value++
  loadFailures(failureNextCursor.value)
}

function prevFailurePage() {
  if (failureIndex.value === 0) return
  failureIndex.value--
  loadFailures(failureCursors.value[failureIndex.value])
}

async function exportFailures() {
  try {
    const blob = await api.adminDownloadCouponTaskFailures(taskId, failureStatus.value)
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `定向发券失败-${detail.value?.task?.taskNo || taskId}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } catch (e) {
    ElMessage.warning(e?.message || '导出失败')
  }
}

function back() {
  router.push('/admin/coupon-task-fails')
}

function statusText(status) {
  return TASK_STATUS[status] || '未知'
}

function fmt(value) {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '—'
}

onMounted(() => {
  loadDetail()
  loadFailures(null)
})
</script>

<template>
  <div class="page">
    <button class="btn-ghost btn-sm back" @click="back">← 返回失败任务</button>

    <PageState :loading="loading" :empty="!detail" :empty-text="loadError || '任务不存在或已删除'">
      <template v-if="detail">
        <section class="task-head panel">
          <div>
            <p class="eyebrow">任务号 {{ detail.task.taskNo }}</p>
            <h1 class="task-title">{{ detail.task.title }}</h1>
            <p class="dim">{{ detail.merchantName }} · {{ detail.templateTitle }}</p>
          </div>
          <span class="pill" :class="'pill-' + detail.task.status">
            {{ statusText(detail.task.status) }}
          </span>
        </section>

        <section class="info panel">
          <div class="info-grid">
            <div><span>名单人数</span>{{ detail.task.totalCount }} 人</div>
            <div><span>成功</span>{{ detail.task.successCount }}</div>
            <div><span>失败</span>{{ detail.task.failedCount }}</div>
            <div><span>待处理</span>{{ detail.openFailCount }}</div>
            <div><span>已解决</span>{{ detail.resolvedFailCount }}</div>
            <div><span>格式错误</span>{{ detail.task.invalidRows }}</div>
            <div><span>重复行</span>{{ detail.task.duplicateRows }}</div>
            <div><span>读取到</span>第 {{ detail.task.readRow || 0 }} 行</div>
            <div><span>创建时间</span>{{ fmt(detail.task.createdAt) }}</div>
            <div><span>失败时间</span>{{ fmt(detail.task.finishedAt) }}</div>
            <div><span>重试方式</span>{{ detail.task.retryMode || '—' }}</div>
            <div><span>父任务</span>{{ detail.parentTaskNo || '—' }}</div>
            <div><span>根任务</span>{{ detail.rootTaskNo || '—' }}</div>
          </div>
        </section>

        <div v-if="detail.task.errorMessage" class="error-box">
          <span class="error-label">失败原因</span>
          <p>{{ detail.task.errorMessage }}</p>
        </div>

        <section class="fail-section">
          <div class="fail-head">
            <h2 class="fail-title">
              失败明细
              <span class="dim">待处理 {{ detail.openFailCount }} · 已解决 {{ detail.resolvedFailCount }}</span>
            </h2>
            <div class="fail-actions">
              <div class="chips">
                <button v-for="s in FAIL_STATUS_OPTIONS" :key="String(s.value)" type="button" class="chip"
                        :class="{ 'chip-plain': failureStatus !== s.value }"
                        @click="pickStatus(s.value)">{{ s.label }}</button>
              </div>
              <button class="btn-ghost btn-sm" @click="exportFailures">导出失败名单</button>
            </div>
          </div>

          <p v-if="detail.task.invalidRows > 0 && failureStatus === 0" class="fail-note">
            另有 {{ detail.task.invalidRows }} 行格式错误，切换到「全部」查看。
          </p>

          <PageState :loading="failureLoading && !failures.length" :empty="!failures.length" :empty-text="emptyText">
            <div class="fail-wrap panel" v-loading="failureLoading"
                 element-loading-text="加载中…"
                 element-loading-background="rgba(255, 255, 255, .72)">
              <el-table :data="failures" style="width:100%">
                <el-table-column label="行号" width="80">
                  <template #default="{ row }"><span class="dim">{{ row.rowNo }}</span></template>
                </el-table-column>
                <el-table-column label="用户 / 输入值" min-width="170">
                  <template #default="{ row }">
                    <span>{{ row.userId || row.inputValue || '—' }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="失败原因" min-width="190">
                  <template #default="{ row }">
                    <div>{{ row.reason }}</div>
                    <div class="dim">{{ row.reasonCode }}</div>
                  </template>
                </el-table-column>
                <el-table-column label="重试次数" width="100">
                  <template #default="{ row }">{{ row.attemptCount }}</template>
                </el-table-column>
                <el-table-column label="状态" width="100">
                  <template #default="{ row }">
                    <span v-if="row.reasonCode === 'INVALID_USER_ID'" class="dim">格式错误</span>
                    <span v-else class="status-pill" :class="row.status === 1 ? 'is-done' : 'is-open'">
                      {{ row.status === 1 ? '已解决' : '待处理' }}
                    </span>
                  </template>
                </el-table-column>
                <el-table-column label="失败时间" width="170">
                  <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
                </el-table-column>
                <el-table-column label="已解决任务" width="130">
                  <template #default="{ row }">
                    <span class="dim">{{ row.resolvedByTaskNo || '—' }}</span>
                  </template>
                </el-table-column>
              </el-table>
            </div>
          </PageState>

          <div v-if="failureTotal > 0" class="cursor-pager">
            <span class="dim">共 {{ failureTotal }} 条 · 第 {{ failureIndex + 1 }} / {{ failurePageCount }} 页</span>
            <button class="btn-ghost btn-sm" :disabled="failureLoading || failureIndex === 0"
                    @click="prevFailurePage">
              上一页
            </button>
            <button class="btn-ghost btn-sm" :disabled="failureLoading || !failureHasMore"
                    @click="nextFailurePage">
              下一页
            </button>
            <el-select v-model="failureSize" size="small" style="width:112px"
                       :disabled="failureLoading" @change="onFailureSize">
              <el-option :value="10" label="10 条/页" />
              <el-option :value="20" label="20 条/页" />
              <el-option :value="50" label="50 条/页" />
              <el-option :value="100" label="100 条/页" />
            </el-select>
          </div>
        </section>
      </template>
    </PageState>
  </div>
</template>

<style scoped>
.back { margin-bottom: 20px; }
.task-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  padding: 24px;
}
.task-title {
  margin: 10px 0 8px;
  font-size: clamp(24px, 3vw, 34px);
  line-height: 1.25;
}
.task-head .dim { font-size: 13px; }
.info { padding: 20px 24px; margin-top: 16px; }
.info-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px 24px;
}
.info-grid > div {
  font-size: 14px;
  font-weight: 600;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.info-grid span {
  display: block;
  margin-bottom: 2px;
  font-size: 12px;
  font-weight: 400;
  letter-spacing: .02em;
  color: var(--ink-mute);
}
.error-box {
  margin-top: 16px;
  padding: 16px 20px;
  border: 2px solid var(--danger);
  background: #fff;
}
.error-label {
  display: inline-block;
  padding: 2px 8px;
  background: var(--danger);
  color: #fff;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .04em;
}
.error-box p {
  margin: 10px 0 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--danger);
}
.fail-section { margin-top: 32px; }
.fail-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}
.fail-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 24px;
  line-height: 1.3;
}
.fail-title .dim { margin-left: 8px; font-size: 13px; font-family: var(--font-sans); }
.fail-actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.chips { display: flex; gap: 8px; flex-wrap: wrap; }
.chips .chip {
  font-family: var(--font-sans);
  font-size: 13px;
  cursor: pointer;
}
.chips .chip.chip-plain { background: transparent; }
.fail-note {
  margin: -4px 0 14px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--ink-mute);
}
.fail-wrap { overflow: hidden; }
.fail-wrap :deep(.el-table) {
  font-size: 14px;
  font-variant-numeric: tabular-nums;
}
.fail-wrap :deep(th.el-table__cell) {
  font-size: 13px;
  letter-spacing: .02em;
}
.fail-wrap :deep(.el-table__header-wrapper th.el-table__cell) {
  border-bottom: 2px solid var(--ink);
}
.pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border: 1.5px solid var(--ink);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .02em;
  white-space: nowrap;
}
.pill-2,
.pill-5 {
  color: var(--danger);
  background: #fff;
  border-color: var(--danger);
}
.pill-4 {
  color: var(--ink);
  background: var(--lime);
  border-color: var(--ink);
}
.pill-3 {
  color: var(--lime);
  background: var(--ink);
  border-color: var(--ink);
}
.pill-6,
.pill-0,
.pill-1,
.pill-7 {
  color: var(--ink-mute);
  background: var(--ink-4);
  border-color: var(--line-2);
}
.status-pill.is-done {
  color: var(--ink);
  background: var(--lime);
  border-color: var(--ink);
}
.status-pill.is-open {
  color: var(--ink);
  background: #fff;
  border-color: var(--ink);
}
.cursor-pager {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  margin-top: 16px;
  flex-wrap: wrap;
}
.cursor-pager .dim { font-size: 13px; }
.cursor-pager .btn-ghost[disabled] { opacity: .35; cursor: not-allowed; }

@media (max-width: 900px) {
  .fail-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
}
@media (max-width: 760px) {
  .info-grid { grid-template-columns: 1fr 1fr; }
  .task-head { flex-direction: column; }
}
</style>
