<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import { fetchAllPages } from '../composables/usePagedList'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const route = useRoute()
const router = useRouter()
const taskId = route.params.id

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)
const task = ref(null)
const coupons = ref([])
const loading = ref(true)
const loadError = ref('')

const failures = ref([])
const failureTotal = ref(0)
const failureSize = ref(20)
// 默认「全部」，先让商家看到所有问题；格式错误行也在这一档
const failureStatus = ref('')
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

const TASK_STATUS = {
  0: '待执行', 1: '执行中', 2: '已中断', 3: '成功',
  4: '部分成功', 5: '失败', 6: '已取消', 7: '解析中'
}
const FAIL_OPTIONS = [
  { value: '', label: '全部' },
  { value: 0, label: '待处理' },
  { value: 1, label: '已解决' }
]

const emptyText = computed(() => {
  if (!task.value) return '没有失败记录'
  if (failureStatus.value === 1) return '没有已解决的失败记录'
  if (failureStatus.value === 0) {
    if ((task.value.failedCount || 0) === 0) {
      return (task.value.invalidRows || 0) > 0
        ? '该任务只有格式错误行，没有用户级失败记录'
        : '该任务在解析/校验阶段失败，没有用户级失败记录'
    }
    return '没有待处理的失败记录'
  }
  if ((task.value.failedCount || 0) === 0 && (task.value.invalidRows || 0) === 0) {
    return '该任务没有失败记录'
  }
  return '没有失败记录'
})

function loadFailures(cursor = null) {
  const seq = ++failureSeq
  failureLoading.value = true
  return merchantApi.couponTaskFailuresCursor(taskId, {
    status: failureStatus.value === '' ? undefined : failureStatus.value,
    size: failureSize.value,
    cursor: cursor || undefined
  }).then(res => {
    if (seq !== failureSeq) return
    failures.value = res.records
    failureHasMore.value = res.hasMore
    failureNextCursor.value = res.nextCursor
    if (res.total !== null && res.total !== undefined) failureTotal.value = res.total
  }).finally(() => {
    if (seq === failureSeq) failureLoading.value = false
  })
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

async function loadTask() {
  loading.value = true
  loadError.value = ''
  try {
    task.value = await merchantApi.couponTask(taskId)
  } catch (e) {
    loadError.value = e?.message || '加载失败'
  } finally {
    loading.value = false
  }
}

async function loadCoupons() {
  try {
    coupons.value = await fetchAllPages(
      (page, size) => merchantApi.coupons({ saleMode: 3, page, size }), 100)
  } catch { /* 已提示 */ }
}

function couponTitle(id) {
  return coupons.value.find(c => c.id === id)?.title || ('券 #' + id)
}

function statusText(status) {
  return TASK_STATUS[status] || '未知'
}

// 黑白海报里用「黑底 / 荧光绿 / 红底 / 白底」四档区分状态，不再用彩色文字
function statusClass(status) {
  if (status === 3) return 'st-ok'
  if (status === 4) return 'st-part'
  if (status === 2 || status === 5) return 'st-bad'
  if (status === 6) return 'st-mute'
  return 'st-run'
}

function fmt(value) {
  return value ? String(value).replace('T', ' ').slice(0, 16) : '—'
}

function canCancel() {
  return task.value && [0, 1, 7].includes(task.value.status)
}

function canRetry() {
  return task.value && (task.value.failedCount || 0) > 0
    && [2, 4, 5].includes(task.value.status)
}

function back() {
  router.push('/merchant/coupon-tasks')
}

async function cancelTask() {
  try {
    await ElMessageBox.confirm(
      '取消后不再发新券，已发出去的券不回收。确认取消？',
      `取消「${task.value.title}」`,
      { confirmButtonText: '取消任务', cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }
  try {
    await merchantApi.cancelCouponTask(taskId)
    ElMessage.success('已取消')
    await loadTask()
    resetFailures()
  } catch { /* 已提示 */ }
}

async function continueTask() {
  const remaining = Math.max(0, (Number(task.value.totalCount) || 0)
    - (Number(task.value.successCount) || 0) - (Number(task.value.failedCount) || 0))
  try {
    await ElMessageBox.confirm(
      `将从上次中断的位置继续发放，剩余约 ${remaining} 人；已成功的不会重发。`,
      `继续发放「${task.value.title}」`,
      { confirmButtonText: '继续发放', cancelButtonText: '取消' }
    )
  } catch { return }
  try {
    await merchantApi.continueCouponTask(taskId)
    ElMessage.success('已创建继续发放任务')
    router.push('/merchant/coupon-tasks')
  } catch { /* 已提示 */ }
}

async function retryTask() {
  try {
    await ElMessageBox.confirm(
      `只重试失败用户（${task.value.failedCount || 0} 人），已成功的不会重发。`,
      `失败重试「${task.value.title}」`,
      { confirmButtonText: '重试', cancelButtonText: '取消' }
    )
  } catch { return }
  try {
    await merchantApi.retryCouponTask(taskId)
    ElMessage.success('已创建失败重试任务')
    router.push('/merchant/coupon-tasks')
  } catch { /* 已提示 */ }
}

async function exportFailures() {
  try {
    const blob = await merchantApi.downloadCouponTaskFailures(taskId, failureStatus.value)
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `定向发券失败-${task.value?.taskNo || taskId}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } catch (e) {
    ElMessage.warning(e?.message || '导出失败')
  }
}

function onLogin() {
  loadTask()
  loadCoupons()
  loadFailures()
}

onMounted(() => {
  if (!loggedIn.value) {
    loading.value = false
    return
  }
  loadTask()
  loadCoupons()
  loadFailures()
})
</script>

<template>
  <MerchantShell wide>
    <MerchantLogin v-if="!loggedIn" @success="onLogin" />

    <template v-else>
      <button class="btn-ghost btn-sm back" @click="back">← 返回定向发券</button>

      <PageState :loading="loading" :empty="!task" :empty-text="loadError || '发券任务不存在'">
        <template v-if="task">
          <section class="task-head panel">
            <div class="task-head-main">
              <p class="eyebrow">定向发券任务</p>
              <h1 class="task-title">{{ task.title }}</h1>
              <p class="task-sub">{{ couponTitle(task.templateId) }} · 任务号 {{ task.taskNo }}</p>
            </div>
            <span class="status-pill" :class="statusClass(task.status)">{{ statusText(task.status) }}</span>
          </section>

          <section class="info panel">
            <div class="info-grid">
              <div><span>名单人数</span>{{ task.totalCount }} 人</div>
              <div><span>成功</span>{{ task.successCount }}</div>
              <div><span>失败</span>{{ task.failedCount }}</div>
              <div><span>格式错误</span>{{ task.invalidRows }}</div>
              <div><span>重复行</span>{{ task.duplicateRows }}</div>
              <div><span>创建时间</span>{{ fmt(task.createdAt) }}</div>
              <div><span>失败时间</span>{{ fmt(task.finishedAt) }}</div>
            </div>

            <!-- 内部实现字段退到折叠区：店主第一眼只需要「发了多少、成了多少」 -->
            <details class="info-more">
              <summary>更多信息</summary>
              <div class="info-grid">
                <div><span>读取到</span>第 {{ task.readRow || 0 }} 行</div>
                <div><span>重试方式</span>{{ task.retryMode || '—' }}</div>
                <div><span>父任务</span>{{ task.parentTaskId ? 'CT' + task.parentTaskId : '—' }}</div>
                <div><span>根任务</span>{{ task.rootTaskId ? 'CT' + task.rootTaskId : '—' }}</div>
              </div>
            </details>
          </section>

          <div v-if="task.errorMessage" class="error-box">
            <span class="error-label">失败原因</span>
            <p>{{ task.errorMessage }}</p>
          </div>

          <section class="fail-section">
            <div class="fail-head">
              <h2 class="fail-title">
                失败明细
                <span class="dim">共 {{ failureTotal }} 条</span>
              </h2>
              <div class="fail-actions">
                <div class="chips">
                  <button v-for="s in FAIL_OPTIONS" :key="String(s.value)" type="button" class="chip"
                          :class="{ 'chip-plain': failureStatus !== s.value }"
                          @click="pickStatus(s.value)">{{ s.label }}</button>
                </div>
                <button class="btn-ghost btn-sm" @click="exportFailures">导出失败名单</button>
              </div>
            </div>

            <p v-if="task.invalidRows > 0 && failureStatus === 0" class="fail-note">
              另有 {{ task.invalidRows }} 行格式错误，切换到「全部」查看。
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
                  <el-table-column label="重试次数" width="100" align="right">
                    <template #default="{ row }">{{ row.attemptCount }}</template>
                  </el-table-column>
                  <el-table-column label="状态" width="110">
                    <template #default="{ row }">
                      <span v-if="row.reasonCode === 'INVALID_USER_ID'" class="dim">格式错误</span>
                      <span v-else class="status-pill" :class="row.status === 1 ? 'st-ok' : 'st-wait'">
                        {{ row.status === 1 ? '已解决' : '待处理' }}
                      </span>
                    </template>
                  </el-table-column>
                  <el-table-column label="失败时间" width="170">
                    <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
                  </el-table-column>
                  <el-table-column label="已解决任务" width="130">
                    <template #default="{ row }">
                      <span class="dim">{{ row.resolvedByTaskId ? 'CT' + row.resolvedByTaskId : '—' }}</span>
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

          <div class="task-actions">
            <button v-if="task.status === 2" class="btn-primary btn-sm" @click="continueTask">继续发放</button>
            <button v-if="canRetry()" class="btn-ghost btn-sm" @click="retryTask">失败重试</button>
            <button v-if="canCancel()" class="btn-ghost btn-sm" @click="cancelTask">取消任务</button>
          </div>
        </template>
      </PageState>
    </template>
  </MerchantShell>
</template>

<style scoped>
.back { margin-bottom: 16px; }

.task-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
  padding: 24px;
}
.task-head-main { min-width: 0; }
.task-title {
  margin: 14px 0 0;
  font-size: clamp(24px, 3vw, 32px);
  line-height: 1.2;
  letter-spacing: 0;
  overflow-wrap: anywhere;
}
.task-sub { margin: 8px 0 0; font-size: 13px; line-height: 1.7; color: var(--text-3); }

.info { padding: 20px 24px; margin-top: 16px; }
.info-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px 24px;
}
.info-more { margin-top: 16px; padding-top: 14px; border-top: 1.5px solid var(--line); }
.info-more summary {
  width: fit-content;
  padding-bottom: 2px;
  border-bottom: 2px solid transparent;
  font-size: 13px;
  font-weight: 700;
  color: var(--text-3);
  cursor: pointer;
  list-style: none;
}
.info-more summary::-webkit-details-marker { display: none; }
.info-more summary::after { content: " ▾"; }
.info-more[open] summary::after { content: " ▴"; }
.info-more summary:hover { color: var(--ink); border-bottom-color: var(--lime); }
.info-more summary:focus-visible { outline: 3px solid var(--ink); outline-offset: 2px; }
.info-more .info-grid { margin-top: 16px; }
.info-grid > div {
  font-size: 15px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.info-grid span {
  display: block;
  margin-bottom: 4px;
  font-size: 12px;
  font-weight: 400;
  letter-spacing: .06em;
  color: var(--text-3);
}

.error-box {
  margin-top: 16px;
  padding: 16px 20px;
  border: 2px solid var(--danger);
  background: var(--ink-1);
}
.error-label {
  display: inline-block;
  padding: 2px 8px;
  font-size: 12px;
  font-weight: 700;
  color: #fff;
  background: var(--danger);
}
.error-box p { margin: 8px 0 0; font-size: 14px; line-height: 1.75; overflow-wrap: anywhere; }

.fail-section { margin-top: 32px; }
.fail-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.fail-title { margin: 0; font-size: 20px; letter-spacing: 0; }
.fail-title .dim { margin-left: 8px; font-size: 12px; }
.fail-actions { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.chips { display: flex; gap: 8px; }
.fail-note { margin: -4px 0 12px; font-size: 13px; line-height: 1.7; color: var(--text-3); }
.fail-wrap { overflow: hidden; background: var(--ink-1); }
.fail-wrap :deep(.el-table) { --el-table-header-bg-color: var(--ink-3); }
.fail-wrap :deep(.el-table th.el-table__cell) { font-weight: 700; }
.fail-wrap :deep(.el-table__inner-wrapper::before) { display: none; }

/* 状态四档：进行中荧光绿、成功黑底、失败红底、结束灰字 */
.status-pill.st-run { background: var(--lime); border-color: var(--ink); }
.status-pill.st-ok { background: var(--ink); border-color: var(--ink); color: var(--lime); }
.status-pill.st-part { background: var(--ink-1); color: var(--ink); }
.status-pill.st-bad { background: var(--danger); border-color: var(--danger); color: #fff; }
.status-pill.st-mute { color: var(--text-3); border-color: var(--line-2); }
.status-pill.st-wait { color: var(--text-3); border-color: var(--line-2); font-weight: 500; }

.cursor-pager {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 16px;
  flex-wrap: wrap;
}
.cursor-pager .dim { margin-right: auto; }
.task-actions { display: flex; gap: 10px; margin-top: 24px; flex-wrap: wrap; }

@media (max-width: 760px) {
  .info-grid { grid-template-columns: 1fr 1fr; }
  .task-head { flex-direction: column; }
  .cursor-pager .dim { margin-right: 0; width: 100%; }
}
</style>