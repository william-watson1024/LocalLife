<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import { fetchAllPages, usePagedList } from '../composables/usePagedList'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)
const coupons = ref([])
const dialog = ref(false)
const detail = ref(null)
const detailOpen = ref(false)
const failures = ref([])
const failureTotal = ref(0)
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

async function openDetail(task) {
  detail.value = task
  detailOpen.value = true
  failures.value = []
  failureTotal.value = 0
  try {
    const res = await merchantApi.couponTaskFailures(task.id, { page: 1, size: 100 })
    failures.value = res.records
    failureTotal.value = res.total
  } catch { /* 已提示 */ }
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
    detailOpen.value = false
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
    detailOpen.value = false
    await refreshTasks()
  } catch { /* 已提示 */ }
}

async function exportFailures(task) {
  try {
    const blob = await merchantApi.downloadCouponTaskFailures(task.id)
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `定向发券失败-${task.taskNo}.xlsx`
    a.click()
    URL.revokeObjectURL(url)
  } catch {
    ElMessage.warning('导出失败')
  }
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
        <p class="eyebrow">Targeted Distribution</p>
        <h1 class="ct-title">定向发券</h1>
        <p class="ct-sub">
          上传 Excel（首列 userId），系统按批发放；发到一半中断可从 checkpoint 继续，
          失败用户可单独重试。
        </p>
        <div class="ct-actions">
          <div class="ct-tabs">
            <span class="chip">共 {{ total }} 个任务</span>
          </div>
          <button class="btn-gold" @click="openCreate">创建发券任务</button>
        </div>
      </section>

      <PageState :loading="loading" :empty="!list.length" empty-text="还没有定向发券任务">
        <div class="ct-table-wrap">
          <table class="ct-table">
            <thead>
              <tr>
                <th>任务 / 券</th>
                <th>名单</th>
                <th>成功 / 失败</th>
                <th>进度</th>
                <th>状态</th>
                <th style="text-align:right">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="task in list" :key="task.id">
                <td>
                  <div class="ct-name">{{ task.title }}</div>
                  <div class="ct-dim">{{ task.taskNo }} · {{ couponTitle(task.templateId) }}</div>
                </td>
                <td>
                  <div>{{ task.totalCount }} 人</div>
                  <div class="ct-dim">重复 {{ task.duplicateRows }} · 格式错 {{ task.invalidRows }}</div>
                </td>
                <td>
                  <span class="ct-ok">{{ task.successCount || 0 }}</span>
                  <span class="ct-sep">/</span>
                  <span class="ct-bad">{{ task.failedCount || 0 }}</span>
                </td>
                <td class="ct-progress-cell">
                  <el-progress :percentage="progress(task)" :stroke-width="6" :show-text="false" />
                  <div class="ct-dim">{{ fmt(task.createdAt) }}</div>
                </td>
                <td>
                  <span class="status-pill" :class="'status-s' + task.status">
                    {{ statusText(task.status) }}
                  </span>
                  <div v-if="task.errorMessage" class="ct-dim ct-error">{{ task.errorMessage }}</div>
                </td>
                <td style="text-align:right" class="ct-op">
                  <button class="btn-ghost btn-sm" @click="openDetail(task)">详情</button>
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

      <el-dialog v-model="dialog" title="创建定向发券任务" width="520px" :close-on-click-modal="false">
        <el-form label-position="top">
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
            <input type="file" accept=".xlsx" @change="chooseFile" />
            <p class="ct-tip">第一个 sheet，首列 userId；V2 最多 10 万行，单文件不超过 10 MB。</p>
          </el-form-item>
        </el-form>
        <template #footer>
          <button class="btn-ghost" style="margin-right:10px" @click="dialog = false">取消</button>
          <button class="btn-gold" :disabled="submitting" @click="submit">
            {{ submitting ? '创建中…' : '创建并发放' }}
          </button>
        </template>
      </el-dialog>

      <el-dialog v-model="detailOpen" :title="detail?.title || '任务详情'" width="720px">
        <template v-if="detail">
          <div class="ct-detail-grid">
            <div><span>任务号</span>{{ detail.taskNo }}</div>
            <div><span>状态</span>{{ statusText(detail.status) }}</div>
            <div><span>名单</span>{{ detail.status === 7 ? '解析中' : detail.totalCount + ' 人' }}</div>
            <div><span>成功 / 失败</span>{{ detail.successCount || 0 }} / {{ detail.failedCount || 0 }}</div>
            <div><span>读取到</span>第 {{ detail.readRow || 0 }} 行</div>
            <div><span>创建时间</span>{{ fmt(detail.createdAt) }}</div>
          </div>
          <div class="ct-detail-actions">
            <button v-if="detail.status === 2" class="btn-gold btn-sm" @click="continueTask(detail)">继续发放</button>
            <button v-if="detail.failedCount > 0" class="btn-ghost btn-sm" @click="retryTask(detail)">失败重试</button>
            <button v-if="detail.failedCount > 0" class="btn-ghost btn-sm"
                    @click="exportFailures(detail)">导出失败名单</button>
          </div>
          <h3 class="ct-detail-title">失败记录（{{ failureTotal }}）</h3>
          <div v-if="failures.length" class="ct-fail-wrap">
            <table class="ct-fail-table">
              <thead><tr><th>行号</th><th>用户</th><th>原因</th><th>时间</th></tr></thead>
              <tbody>
                <tr v-for="f in failures" :key="f.id">
                  <td>{{ f.rowNo }}</td>
                  <td>{{ f.userId || f.inputValue || '—' }}</td>
                  <td>{{ f.reason }}</td>
                  <td>{{ fmt(f.createdAt) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-else class="ct-tip">暂无失败记录</p>
        </template>
      </el-dialog>
    </template>
  </MerchantShell>
</template>

<style scoped>
.ct-head { padding: 10px 0 26px; }
.ct-title { margin: 14px 0 0; font-size: clamp(27px, 4vw, 38px); line-height: 1.2; letter-spacing: .04em; }
.ct-sub { margin: 12px 0 0; max-width: 680px; font-size: 13px; line-height: 1.9; color: var(--text-2); }
.ct-actions { display: flex; align-items: center; justify-content: space-between; gap: 16px; margin-top: 26px; flex-wrap: wrap; }
.ct-tabs { display: flex; gap: 10px; }
.ct-table-wrap { overflow-x: auto; border: 1px solid var(--line); border-radius: var(--r-md); background: linear-gradient(180deg, var(--ink-3), var(--ink-2)); }
.ct-table { width: 100%; min-width: 900px; border-collapse: collapse; }
.ct-table th { padding: 13px 16px; text-align: left; font-size: 10.5px; font-weight: 500; letter-spacing: .16em; color: var(--text-3); border-bottom: 1px solid var(--line); white-space: nowrap; }
.ct-table td { padding: 16px; vertical-align: middle; border-bottom: 1px solid rgba(255,255,255,.05); font-size: 13px; }
.ct-table tr:last-child td { border-bottom: none; }
.ct-name { margin-bottom: 7px; font-size: 14px; line-height: 1.5; }
.ct-dim { margin-top: 5px; font-size: 11px; line-height: 1.6; color: var(--text-3); }
.ct-error { color: #d98a8a; max-width: 220px; }
.ct-ok { color: #7fc99a; }
.ct-bad { color: #d98a8a; }
.status-s0, .status-s1 { color: #d9b64e; }
.status-s2, .status-s5 { color: #d98a8a; }
.status-s3 { color: #7fc99a; }
.status-s4 { color: #d9b64e; }
.status-s6 { color: var(--text-3); }
.status-s7 { color: #9db7d9; }
.ct-sep { margin: 0 5px; color: var(--text-3); }
.ct-progress-cell { min-width: 150px; }
.ct-more { text-align: center; margin-top: 24px; }
.ct-op { white-space: nowrap; }
.ct-op button { margin-left: 4px; }
.ct-tip { margin: 6px 0 0; font-size: 11.5px; line-height: 1.8; color: var(--text-3); }
.ct-detail-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 10px 20px; padding: 4px 0 16px; }
.ct-detail-grid div { font-size: 13px; }
.ct-detail-grid span { display: block; margin-bottom: 3px; font-size: 10.5px; letter-spacing: .12em; color: var(--text-3); }
.ct-detail-actions { display: flex; gap: 8px; padding-bottom: 18px; flex-wrap: wrap; }
.ct-detail-title { margin: 0 0 10px; font-size: 13px; font-weight: 500; color: var(--text-2); }
.ct-fail-wrap { max-height: 320px; overflow: auto; border: 1px solid var(--line); border-radius: var(--r-sm); }
.ct-fail-table { width: 100%; border-collapse: collapse; font-size: 12px; }
.ct-fail-table th, .ct-fail-table td { padding: 9px 12px; text-align: left; border-bottom: 1px solid rgba(255,255,255,.05); }
.ct-fail-table th { color: var(--text-3); font-weight: 500; position: sticky; top: 0; background: var(--ink-2); }
@media (max-width: 620px) {
  .ct-actions { align-items: stretch; }
  .ct-actions .btn-gold { width: 100%; }
  .ct-detail-grid { grid-template-columns: 1fr; }
}
</style>
