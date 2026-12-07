<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import { fetchAllPages, usePagedList } from '../composables/usePagedList'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const router = useRouter()
const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)
const coupons = ref([])
const dialog = ref(false)
const submitting = ref(false)
const form = ref({ templateId: '', title: '', file: null })
let timer = null

const { list, total, hasMore, loading, loadingMore, load } = usePagedList(
  (page, size) => merchantApi.couponTasks({ page, size }),
  10
)

const statusMap = {
  0: '待执行',
  1: '执行中',
  2: '已中断',
  3: '成功',
  4: '部分成功',
  5: '失败',
  6: '已取消',
  7: '解析中'
}

function statusText(status) {
  return statusMap[status] || '未知'
}

// 黑白海报里用「黑底 / 荧光绿 / 红底 / 白底」四档区分状态，不再用彩色文字
function statusClass(status) {
  if (status === 3) return 'st-ok'
  if (status === 4) return 'st-part'
  if (status === 2 || status === 5) return 'st-bad'
  if (status === 6) return 'st-mute'
  return 'st-run'
}

function active(task) {
  return task.status === 0 || task.status === 1 || task.status === 7
}

function progress(task) {
  const totalCount = Number(task.totalCount) || 0
  if (totalCount <= 0) return 0
  return Math.min(100, Math.round(((Number(task.successCount) || 0)
    + (Number(task.failedCount) || 0)) / totalCount * 100))
}

function couponTitle(id) {
  return coupons.value.find(c => c.id === id)?.title || ('券 #' + id)
}

function fmt(t) {
  return t ? String(t).replace('T', ' ').slice(0, 16) : '—'
}

async function loadCoupons() {
  try {
    coupons.value = await fetchAllPages((page, size) =>
      merchantApi.coupons({ saleMode: 3, page, size }), 100)
  } catch { /* 已提示 */ }
}

async function refreshTasks() {
  try {
    const res = await merchantApi.couponTasks({ page: 1, size: 50 })
    list.value = res.records
    total.value = res.total
    hasMore.value = res.hasMore
  } catch { /* 轮询失败不打扰 */ }
}

function startPolling() {
  stopPolling()
  timer = setInterval(() => {
    if (list.value.some(active)) refreshTasks()
  }, 2000)
}

function stopPolling() {
  if (timer) clearInterval(timer)
  timer = null
}

function openCreate() {
  form.value = { templateId: coupons.value[0]?.id || '', title: '', file: null }
  dialog.value = true
}

function chooseFile(event) {
  const file = event.target.files?.[0]
  if (!file) return
  if (!file.name.toLowerCase().endsWith('.xlsx')) {
    ElMessage.warning('请选择 .xlsx 文件')
    event.target.value = ''
    return
  }
  form.value.file = file
}

async function submit() {
  if (submitting.value) return
  if (!form.value.templateId) return ElMessage.warning('请选择定向券')
  if (!form.value.file) return ElMessage.warning('请选择 Excel 文件')
  const fd = new FormData()
  fd.append('templateId', form.value.templateId)
  if (form.value.title.trim()) fd.append('title', form.value.title.trim())
  fd.append('file', form.value.file)
  submitting.value = true
  try {
    await merchantApi.createCouponTask(fd)
    ElMessage.success('任务已创建，正在解析名单')
    dialog.value = false
    await refreshTasks()
    startPolling()
  } catch { /* 已提示 */ } finally {
    submitting.value = false
  }
}

function goDetail(taskId) {
  router.push('/merchant/coupon-tasks/' + taskId)
}

async function cancelTask(task) {
  try {
    await ElMessageBox.confirm(
      '取消后不再发新券，已发出去的券不回收。确认取消？',
      `取消「${task.title}」`,
      { confirmButtonText: '取消任务', cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }
  try {
    await merchantApi.cancelCouponTask(task.id)
    ElMessage.success('已取消')
    await refreshTasks()
  } catch { /* 已提示 */ }
}

async function continueTask(task) {
  const remaining = Math.max(0, (Number(task.totalCount) || 0)
    - (Number(task.successCount) || 0) - (Number(task.failedCount) || 0))
  try {
    await ElMessageBox.confirm(
      `系统将从 checkpoint 继续，剩余约 ${remaining} 人；已成功的不会重发。`,
      `继续发放「${task.title}」`,
      { confirmButtonText: '继续发放', cancelButtonText: '取消' }
    )
  } catch { return }
  try {
    await merchantApi.continueCouponTask(task.id)
    ElMessage.success('已创建继续发放任务')
    await refreshTasks()
  } catch { /* 已提示 */ }
}

async function retryTask(task) {
  try {
    await ElMessageBox.confirm(
      `只重试失败用户（${task.failedCount || 0} 人），已成功的不会重发。`,
      `失败重试「${task.title}」`,
      { confirmButtonText: '重试', cancelButtonText: '取消' }
    )
  } catch { return }
  try {
    await merchantApi.retryCouponTask(task.id)
    ElMessage.success('已创建失败重试任务')
    await refreshTasks()
  } catch { /* 已提示 */ }
}

onMounted(async () => {
  if (!loggedIn.value) return
  await Promise.all([loadCoupons(), load(true)])
  startPolling()
})

onUnmounted(stopPolling)
</script>

<template>
  <MerchantShell wide>
    <MerchantLogin v-if="!loggedIn" @success="load(true); loadCoupons()" />

    <template v-else>
      <section class="ct-head">
        <p class="eyebrow">名单发放</p>
        <h1 class="ct-title">定向发券</h1>
        <p class="ct-sub">
          上传 Excel（首列 userId），系统按批发放；发到一半中断可从 checkpoint 继续，
          失败用户可单独重试。
        </p>
        <div class="ct-actions">
          <div class="ct-tabs">
            <span class="chip">共 {{ total }} 个任务</span>
          </div>
          <button class="btn-primary" @click="openCreate">创建发券任务</button>
        </div>
      </section>

      <PageState :loading="loading" :empty="!list.length" empty-text="还没有定向发券任务">
        <div class="panel ct-table-wrap">
          <table class="ct-table">
            <thead>
              <tr>
                <th>任务 / 券</th>
                <th class="num">名单</th>
                <th class="num">成功 / 失败</th>
                <th>进度</th>
                <th>状态</th>
                <th class="act">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="task in list" :key="task.id">
                <td>
                  <div class="ct-name">{{ task.title }}</div>
                  <div class="ct-dim">{{ task.taskNo }} · {{ couponTitle(task.templateId) }}</div>
                </td>
                <td class="num">
                  <div class="ct-count">{{ task.totalCount }} 人</div>
                  <div class="ct-dim">重复 {{ task.duplicateRows }} · 格式错 {{ task.invalidRows }}</div>
                </td>
                <td class="num">
                  <span class="ct-ok" :class="{ 'ct-zero': !task.successCount }">{{ task.successCount || 0 }}</span>
                  <span class="ct-sep">/</span>
                  <span class="ct-bad" :class="{ 'ct-zero': !task.failedCount }">{{ task.failedCount || 0 }}</span>
                </td>
                <td class="ct-progress-cell">
                  <el-progress :percentage="progress(task)" :stroke-width="6" :show-text="false"
                               color="var(--ink)" />
                  <div class="ct-dim">{{ fmt(task.createdAt) }}</div>
                </td>
                <td>
                  <span class="status-pill" :class="statusClass(task.status)">
                    {{ statusText(task.status) }}
                  </span>
                  <div v-if="task.errorMessage" class="ct-dim ct-error">{{ task.errorMessage }}</div>
                </td>
                <td class="act ct-op">
                  <button class="btn-ghost btn-sm" @click="goDetail(task.id)">详情</button>
                  <button v-if="task.status === 2" class="btn-ghost btn-sm"
                          @click="continueTask(task)">继续发放</button>
                  <button v-if="task.failedCount > 0 && (task.status === 2 || task.status === 4 || task.status === 5)"
                          class="btn-ghost btn-sm" @click="retryTask(task)">失败重试</button>
                  <button v-if="task.status === 0 || task.status === 1 || task.status === 7" class="btn-ghost btn-sm"
                          @click="cancelTask(task)">取消</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="hasMore" class="ct-more">
          <button class="btn-ghost" :disabled="loadingMore" @click="load(false)">
            {{ loadingMore ? '加载中…' : '加载更多' }}
          </button>
        </div>
      </PageState>

      <el-dialog v-model="dialog" title="创建定向发券任务" width="min(520px, 92vw)" class="ct-dialog" :close-on-click-modal="false">
        <el-form class="ct-form" label-position="top">
          <el-form-item label="定向券">
            <el-select v-model="form.templateId" placeholder="选择一张定向券" style="width:100%">
              <el-option v-for="c in coupons" :key="c.id" :label="`${c.title}（剩余 ${c.totalCount - c.issuedCount}）`"
                         :value="c.id" />
            </el-select>
            <p v-if="!coupons.length" class="ct-tip">
              还没有定向券，先到「券管理」创建一张 saleMode=3 的定向券。
            </p>
          </el-form-item>
          <el-form-item label="任务名称（可选）">
            <el-input v-model="form.title" maxlength="64" show-word-limit
                      placeholder="默认：券名 + 定向发券" />
          </el-form-item>
          <el-form-item label="用户名单 Excel">
            <input class="ct-file" type="file" accept=".xlsx" @change="chooseFile" />
            <p class="ct-tip">第一个 sheet，首列 userId；V2 最多 10 万行，单文件不超过 10 MB。</p>
          </el-form-item>
        </el-form>
        <template #footer>
          <button class="btn-ghost" style="margin-right:10px" @click="dialog = false">取消</button>
          <button class="btn-primary" :disabled="submitting" @click="submit">
            {{ submitting ? '创建中…' : '创建并发放' }}
          </button>
        </template>
      </el-dialog>
    </template>
  </MerchantShell>
</template>

<style scoped>
.ct-head { padding-top: 8px; }
.ct-title {
  margin: 16px 0 0;
  font-size: clamp(30px, 4.4vw, 44px);
  line-height: 1.12;
  letter-spacing: 0;
}
.ct-sub { margin: 12px 0 0; max-width: 680px; font-size: 14px; line-height: 1.8; color: var(--text-2); }
.ct-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin: 28px 0 24px;
  flex-wrap: wrap;
}
.ct-tabs { display: flex; gap: 8px; }

.ct-table-wrap {
  overflow-x: auto;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.ct-table { width: 100%; min-width: 900px; border-collapse: collapse; }
.ct-table th {
  padding: 12px 16px;
  text-align: left;
  background: var(--ink-3);
  border-bottom: 1px solid var(--ink);
  border-right: 1px solid var(--line);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .06em;
  color: var(--ink);
  white-space: nowrap;
}
.ct-table th:last-child { border-right: 0; }
.ct-table td {
  padding: 16px;
  vertical-align: middle;
  border-bottom: 1px solid var(--line);
  border-right: 1px solid var(--line);
  font-size: 14px;
}
.ct-table td:last-child { border-right: 0; }
.ct-table tbody tr:last-child td { border-bottom: 0; }
.ct-table tbody tr:hover { background: rgba(217, 255, 74, .22); }
.ct-table th.num,
.ct-table th.act { text-align: right; }
.ct-table .num { text-align: right; font-variant-numeric: tabular-nums; white-space: nowrap; }
.ct-table .act { text-align: right; }

.ct-name {
  margin-bottom: 5px;
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 700;
  line-height: 1.5;
}
.ct-count { font-weight: 700; }
.ct-dim { margin-top: 4px; font-size: 12px; line-height: 1.6; color: var(--text-3); }
.ct-error { max-width: 220px; color: var(--danger); white-space: normal; }
.ct-ok { color: var(--ink); font-weight: 800; font-variant-numeric: tabular-nums; }
.ct-bad { color: var(--danger); font-weight: 700; font-variant-numeric: tabular-nums; }
/* 数量为 0 时压成灰字，避免「5000 / 0」里的红 0 被误读成出错 */
.ct-zero { color: var(--text-3); font-weight: 500; }
.ct-sep { margin: 0 5px; color: var(--text-3); }

/* 状态四档：进行中荧光绿、成功黑底、失败红底、结束灰字 */
.status-pill.st-run { background: var(--lime); border-color: var(--ink); }
.status-pill.st-ok { background: var(--ink); border-color: var(--ink); color: var(--lime); }
.status-pill.st-part { background: var(--ink-1); color: var(--ink); }
.status-pill.st-bad { background: var(--danger); border-color: var(--danger); color: #fff; }
.status-pill.st-mute { color: var(--text-3); border-color: var(--line-2); }

.ct-progress-cell { min-width: 150px; }
.ct-progress-cell :deep(.el-progress) { margin-bottom: 4px; }
.ct-progress-cell :deep(.el-progress-bar__outer) { background: var(--ink-4); border-radius: 0; }
.ct-progress-cell :deep(.el-progress-bar__inner) { border-radius: 0; }
.ct-more { text-align: center; margin-top: 24px; }
.ct-op { white-space: nowrap; }
.ct-op button { margin-left: 4px; }

.ct-tip { margin: 6px 0 0; font-size: 13px; line-height: 1.8; color: var(--text-3); }
.ct-file {
  width: 100%;
  padding: 10px;
  border: 2px dashed var(--line-2);
  background: var(--ink-3);
  font-family: var(--font-sans);
  font-size: 13px;
  color: var(--text-2);
}
.ct-file::file-selector-button {
  margin-right: 12px;
  padding: 7px 14px;
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--lime);
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: 700;
  color: var(--ink);
  cursor: pointer;
}
.ct-file::file-selector-button:hover { background: var(--ink); color: var(--lime); }

@media (max-width: 620px) {
  .ct-actions { align-items: stretch; }
  .ct-actions .btn-primary { width: 100%; }
}
</style>

<style>
/* el-dialog 被 teleport 到 body，scoped 样式够不到；用专属类名去掉 Element 的柔光投影 */
.ct-dialog { box-shadow: none !important; }
</style>
