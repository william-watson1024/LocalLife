<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import { usePagedList } from '../composables/usePagedList'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)
// 店员只读券列表：新建券、上下架、定向发券都是店长专属，后端也会按角色拒绝
const isOwner = computed(() => merchantAuth.staff?.role === 1)
const tab = ref('all')

const {
  list, total, hasMore, loading, loadingMore, load
} = usePagedList(
  (page, size) => merchantApi.coupons({
    page,
    size,
    status: tab.value === 'all' ? undefined : tab.value
  }),
  10
)

const dialog = ref(false)
const submitting = ref(false)
const form = ref(newForm())

function pad(n) {
  return String(n).padStart(2, '0')
}

function localDateTime(date) {
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
    + `T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

function newForm() {
  return {
    title: '',
    saleMode: 2,
    thresholdAmount: 100,
    discountAmount: 30,
    totalCount: 200,
    perUserLimit: 1,
    validDays: 30,
    startAt: localDateTime(new Date()),
    endAt: localDateTime(new Date(Date.now() + 3600_000))
  }
}

function loadList() {
  load(true)
}

function pickTab(value) {
  if (tab.value === value) return
  tab.value = value
  load(true)
}

function openCreate() {
  form.value = newForm()
  dialog.value = true
}

// 切回普通券/定向券时清掉活动时间，避免把旧值提交上去被后端拒绝
watch(() => form.value.saleMode, (mode) => {
  if (mode !== 2) {
    form.value.startAt = ''
    form.value.endAt = ''
  } else if (!form.value.startAt || !form.value.endAt) {
    form.value.startAt = localDateTime(new Date())
    form.value.endAt = localDateTime(new Date(Date.now() + 3600_000))
  }
})

function validate() {
  const f = form.value
  if (!String(f.title || '').trim()) return '请输入券名称'
  if (!(Number(f.thresholdAmount) > 0)) return '门槛金额必须大于 0'
  if (!(Number(f.discountAmount) > 0)) return '优惠金额必须大于 0'
  if (Number(f.discountAmount) > Number(f.thresholdAmount)) return '优惠金额不能大于门槛金额'
  if (!(Number(f.totalCount) >= 1)) return '发行量至少 1 张'
  if (!(Number(f.perUserLimit) >= 1)) return '每人限领至少 1 张'
  if (!(Number(f.validDays) >= 1)) return '有效天数至少 1 天'
  if (f.saleMode === 2) {
    if (!f.startAt || !f.endAt) return '秒杀券必须设置开始和结束时间'
    if (new Date(f.endAt) <= new Date(f.startAt)) return '结束时间必须晚于开始时间'
    if (new Date(f.endAt) <= new Date()) return '结束时间必须晚于当前时间'
  }
  return ''
}

async function submit() {
  if (submitting.value) return
  const error = validate()
  if (error) return ElMessage.warning(error)

  const f = form.value
  const flash = f.saleMode === 2
  submitting.value = true
  try {
    await merchantApi.createCoupon({
      title: f.title.trim(),
      thresholdAmount: Number(f.thresholdAmount),
      discountAmount: Number(f.discountAmount),
      totalCount: Number(f.totalCount),
      perUserLimit: Number(f.perUserLimit),
      validDays: Number(f.validDays),
      saleMode: Number(f.saleMode),
      startAt: flash ? f.startAt : null,
      endAt: flash ? f.endAt : null
    })
    ElMessage.success('优惠券已创建')
    dialog.value = false
    await loadList()
  } catch { /* 已提示 */ } finally {
    submitting.value = false
  }
}

async function toggleStatus(row) {
  const next = row.status === 1 ? 0 : 1
  const action = next === 1 ? '上架' : '下架'
  try {
    const tip = row.saleMode === 3
      ? (next === 1 ? '上架后可以创建定向发券任务；定向券不会出现在券中心。' : '下架后不能再创建新的定向发券任务，已发券不受影响。')
      : (next === 1 ? '上架后用户可以在券页看到并领取，确认上架？' : '下架后用户将不能继续领取，确认下架？')
    await ElMessageBox.confirm(
      tip,
      `${action}「${row.title}」`,
      { confirmButtonText: action, cancelButtonText: '取消', type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await merchantApi.updateCouponStatus(row.id, next)
    ElMessage.success(`${action}成功`)
    await loadList()
  } catch { /* 已提示 */ }
}

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')
const isFlash = (row) => row.saleMode === 2
const isEnded = (row) => isFlash(row) && row.endAt && new Date(row.endAt) <= new Date()

function statusText(row) {
  if (row.status !== 1) return '已下架'
  return isEnded(row) ? '已结束' : '上架中'
}

function typeText(row) {
  if (row.saleMode === 3) return '定向券'
  return isFlash(row) ? '秒杀券' : '普通券'
}

function progress(row) {
  const total = Number(row.totalCount) || 0
  const issued = Number(row.issuedCount) || 0
  if (total <= 0) return 0
  return Math.min(100, Math.round((issued / total) * 100))
}

function timeText(row) {
  if (row.saleMode === 3) return `名单发放；领取后 ${row.validDays} 天有效`
  if (!isFlash(row)) return `领取后 ${row.validDays} 天有效`
  return `${fmt(row.startAt)} 至 ${fmt(row.endAt)}`
}

onMounted(() => {
  if (loggedIn.value) loadList()
})
</script>

<template>
  <MerchantShell wide>
    <MerchantLogin v-if="!loggedIn" @success="loadList" />

    <template v-else>
      <section class="mc-head">
        <p class="eyebrow">优惠券</p>
        <h1 class="mc-title">店铺优惠券</h1>
        <p class="mc-sub">创建普通券或限时秒杀券；用户领券后到店消费，秒杀券由 Redis 预扣 + 异步落库。</p>

        <div class="mc-actions">
          <div class="mc-tabs">
            <button type="button" class="chip" :class="{ 'chip-plain': tab !== 'all' }" @click="pickTab('all')">全部</button>
            <button type="button" class="chip" :class="{ 'chip-plain': tab !== '1' }" @click="pickTab('1')">上架中</button>
            <button type="button" class="chip" :class="{ 'chip-plain': tab !== '0' }" @click="pickTab('0')">已下架</button>
          </div>
          <div v-if="isOwner" class="mc-buts">
            <router-link class="btn-ghost mc-create" to="/merchant/coupon-tasks">定向发券</router-link>
            <button class="btn-primary mc-create" @click="openCreate">新建优惠券</button>
          </div>
        </div>
      </section>

      <PageState :loading="loading" :empty="!list.length"
                 :empty-text="isOwner ? '还没有优惠券，创建一张开始' : '还没有优惠券'">
        <div class="panel mc-table-wrap">
          <table class="mc-table">
            <thead>
              <tr>
                <th>券名称</th>
                <th class="num">优惠</th>
                <th>发行进度</th>
                <th>时间 / 限领</th>
                <th>状态</th>
                <th v-if="isOwner" class="act">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in list" :key="row.id">
                <td>
                  <div class="mc-name">{{ row.title }}</div>
                  <span class="status-pill mc-type">{{ typeText(row) }}</span>
                </td>
                <td class="num">
                  <div class="mc-amount">¥{{ Number(row.discountAmount).toFixed(2) }}</div>
                  <div class="mc-dim">满 {{ Number(row.thresholdAmount).toFixed(2) }} 可用</div>
                </td>
                <td class="mc-progress-cell">
                  <el-progress :percentage="progress(row)" :stroke-width="6" :show-text="false"
                               color="var(--ink)" />
                  <div class="mc-dim">已领 {{ row.issuedCount || 0 }} / {{ row.totalCount }} 张</div>
                </td>
                <td>
                  <div class="mc-time">{{ timeText(row) }}</div>
                  <div class="mc-dim">每人限领 {{ row.perUserLimit }} 张</div>
                </td>
                <td>
                  <span class="status-pill" :class="row.status === 1 && !isEnded(row) ? 'status-20' : 'status-80'">
                    {{ statusText(row) }}
                  </span>
                </td>
                <td v-if="isOwner" class="act">
                  <button class="btn-ghost btn-sm"
                          :disabled="row.status !== 1 && isEnded(row)"
                          @click="toggleStatus(row)">
                    {{ row.status === 1 ? '下架' : '上架' }}
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="hasMore" class="mc-more">
          <button class="btn-ghost" :disabled="loadingMore" @click="load(false)">
            {{ loadingMore ? '加载中…' : `加载更多（共 ${total} 张）` }}
          </button>
        </div>
      </PageState>

      <el-dialog v-model="dialog" title="新建优惠券" width="min(560px, 92vw)" class="mc-dialog" :close-on-click-modal="false">
        <el-form class="mc-form" label-position="top" @submit.prevent="submit">
          <el-form-item label="券名称">
            <el-input v-model="form.title" maxlength="64" show-word-limit
                      placeholder="例如：限时秒杀 · 满 300 减 150" />
          </el-form-item>

          <el-form-item label="券类型">
            <el-radio-group v-model="form.saleMode">
              <el-radio :value="1">普通券</el-radio>
              <el-radio :value="2">限时秒杀</el-radio>
              <el-radio :value="3">定向券（上传名单发放）</el-radio>
            </el-radio-group>
          </el-form-item>

          <div class="mc-form-grid">
            <el-form-item label="门槛金额（元）">
              <el-input-number v-model="form.thresholdAmount" :min="0.01" :max="999999"
                               :precision="2" :step="10" controls-position="right" style="width:100%" />
            </el-form-item>
            <el-form-item label="优惠金额（元）">
              <el-input-number v-model="form.discountAmount" :min="0.01" :max="999999"
                               :precision="2" :step="5" controls-position="right" style="width:100%" />
            </el-form-item>
            <el-form-item label="发行量（张）">
              <el-input-number v-model="form.totalCount" :min="1" :max="100000" :step="50"
                               controls-position="right" style="width:100%" />
            </el-form-item>
            <el-form-item label="每人限领（张）">
              <el-input-number v-model="form.perUserLimit" :min="1" :max="10"
                               controls-position="right" style="width:100%" />
            </el-form-item>
            <el-form-item label="领取后有效天数">
              <el-input-number v-model="form.validDays" :min="1" :max="365"
                               controls-position="right" style="width:100%" />
            </el-form-item>
          </div>

          <template v-if="form.saleMode === 2">
            <el-form-item label="开始时间">
              <el-date-picker v-model="form.startAt" type="datetime"
                              value-format="YYYY-MM-DDTHH:mm:ss" placeholder="活动开始时间"
                              style="width:100%" />
            </el-form-item>
            <el-form-item label="结束时间">
              <el-date-picker v-model="form.endAt" type="datetime"
                              value-format="YYYY-MM-DDTHH:mm:ss" placeholder="活动结束时间"
                              style="width:100%" />
            </el-form-item>
            <p class="mc-tip">秒杀券创建后会立即预热 Redis 库存；到点用户即可抢购。</p>
          </template>
        </el-form>

        <template #footer>
          <button class="btn-ghost" style="margin-right:10px" @click="dialog = false">取消</button>
          <button class="btn-primary" :disabled="submitting" @click="submit">
            {{ submitting ? '创建中…' : '创建' }}
          </button>
        </template>
      </el-dialog>
    </template>
  </MerchantShell>
</template>

<style scoped>
.mc-head { padding-top: 8px; }
.mc-title {
  margin: 16px 0 0;
  font-size: clamp(30px, 4.4vw, 44px);
  line-height: 1.12;
  letter-spacing: 0;
}
.mc-sub { margin: 12px 0 0; max-width: 640px; font-size: 14px; line-height: 1.8; color: var(--text-2); }
.mc-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin: 28px 0 24px;
  flex-wrap: wrap;
}
.mc-tabs { display: flex; gap: 8px; }
.mc-buts { display: flex; gap: 8px; flex-wrap: wrap; }
.mc-create { padding: 11px 22px; }

.mc-table-wrap {
  overflow-x: auto;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.mc-table { width: 100%; min-width: 800px; border-collapse: collapse; }
.mc-table th {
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
.mc-table th:last-child { border-right: 0; }
.mc-table td {
  padding: 16px;
  vertical-align: middle;
  border-bottom: 1px solid var(--line);
  border-right: 1px solid var(--line);
  font-size: 14px;
}
.mc-table td:last-child { border-right: 0; }
.mc-table tbody tr:last-child td { border-bottom: 0; }
.mc-table tbody tr:hover { background: rgba(217, 255, 74, .22); }
.mc-table th.num,
.mc-table th.act { text-align: right; }
.mc-table .num { text-align: right; font-variant-numeric: tabular-nums; white-space: nowrap; }
.mc-table .act { text-align: right; }

.mc-name {
  margin-bottom: 8px;
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 700;
  line-height: 1.5;
}
/* 类型标签比状态弱一档：灰字细描边，把荧光绿留给真正要看的「上架中 / 已结束」 */
.mc-type { color: var(--text-3); border-color: var(--line-2); font-weight: 500; }
.mc-amount { font-size: 17px; font-weight: 800; letter-spacing: -.01em; color: var(--ink); }
.mc-dim { margin-top: 4px; font-size: 12px; line-height: 1.6; color: var(--text-3); }
.mc-time { font-size: 13px; line-height: 1.6; color: var(--text-2); white-space: nowrap; }
.mc-progress-cell { min-width: 150px; }
.mc-progress-cell :deep(.el-progress) { margin-bottom: 4px; }
.mc-progress-cell :deep(.el-progress-bar__outer) { background: var(--ink-4); border-radius: 0; }
.mc-progress-cell :deep(.el-progress-bar__inner) { border-radius: 0; }
.mc-more { text-align: center; margin-top: 24px; }

.mc-form { margin-top: 4px; }
.mc-form-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 0 16px; }
.mc-tip { margin: 0; font-size: 13px; line-height: 1.8; color: var(--text-3); }

@media (max-width: 620px) {
  .mc-form-grid { grid-template-columns: 1fr; }
  .mc-actions { align-items: stretch; }
  .mc-buts { width: 100%; }
  .mc-create { flex: 1 1 0; }
}
</style>

<style>
/* el-dialog 被 teleport 到 body，scoped 样式够不到；用专属类名去掉 Element 的柔光投影 */
.mc-dialog { box-shadow: none !important; }
</style>
