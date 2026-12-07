<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi } from '../api'
import PageState from '../components/PageState.vue'

const route = useRoute()
const router = useRouter()

// 状态色阶统一走共享 .status-pill：status-10 荧光绿＝需注意，
// status-20 黑底＝强提示，status-30 灰字＝已结束，留空＝中性正常态。
const PLATFORM_STATUS = {
  0: { text: '已停用', cls: 'status-20' },
  1: { text: '正常', cls: '' }
}

const OPEN_STATUS = {
  0: { text: '待开业', cls: 'status-10' },
  1: { text: '营业中', cls: '' },
  2: { text: '停业', cls: 'status-30' }
}

const detail = ref(null)
const loading = ref(true)
const error = ref('')
const saving = ref(false)
const ratePercent = ref(null)
let loadSeq = 0

const merchantId = computed(() => String(route.params.id ?? ''))

const countText = (v) => (v === null || v === undefined || v === '' ? '—' : v)

function moneyText(v) {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  return Number.isNaN(n) ? '¥' + v : '¥' + n.toFixed(2)
}

function percentText(v) {
  if (v === null || v === undefined || v === '') return '—'
  const n = Number(v)
  if (Number.isNaN(n)) return String(v)
  return (n * 100).toFixed(2).replace(/\.?0+$/, '') + '%'
}

const ratingText = (v) => (
  v === null || v === undefined || v === '' ? '—' : Number(v).toFixed(1)
)
const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

const platformStatus = computed(() => {
  const status = detail.value?.status
  return PLATFORM_STATUS[status] || { text: status == null ? '—' : String(status), cls: '' }
})

const openStatus = computed(() => {
  const status = detail.value?.openStatus
  return OPEN_STATUS[status] || { text: status == null ? '—' : String(status), cls: '' }
})

const hasOverride = computed(() => {
  const rate = detail.value?.commissionRate
  return rate !== null && rate !== undefined && rate !== ''
})

const ratePlaceholder = computed(() => {
  const rate = detail.value?.effectiveCommissionRate
  return rate == null ? '0–100' : `跟随全局（${percentText(rate)}）`
})

const statItems = computed(() => {
  const d = detail.value
  if (!d) return []
  const pendingCount = d.pendingSettlementCount == null ? '' : `${d.pendingSettlementCount} 笔`
  return [
    { label: '商品 / 在售', value: `${countText(d.productCount)} / ${countText(d.onShelfCount)}` },
    { label: '店员', value: countText(d.staffCount) },
    { label: '券模板', value: countText(d.couponTemplateCount) },
    { label: '已支付订单', value: countText(d.paidOrderCount) },
    { label: '已核销订单', value: countText(d.verifiedOrderCount) },
    { label: '成交额', value: moneyText(d.gmv), money: true },
    {
      label: '待打款',
      value: moneyText(d.pendingSettlementAmount),
      note: pendingCount,
      money: true
    }
  ]
})

function syncRateInput() {
  const override = detail.value?.commissionRate
  if (override === null || override === undefined || override === '') {
    ratePercent.value = null
    return
  }
  const n = Number(override)
  ratePercent.value = Number.isNaN(n) ? null : Number((n * 100).toFixed(2))
}

function errorText(e) {
  return e?.kind === 'network' ? '网络异常，请稍后重试' : (e?.message || '商家详情加载失败')
}

/**
 * silent 用于保存/恢复后的刷新：保留当前页面，不闪整页骨架；
 * 首次进入和手动重试仍走 loading 骨架。
 */
async function loadDetail({ silent = false } = {}) {
  const id = merchantId.value
  const seq = ++loadSeq
  if (!silent) loading.value = true
  error.value = ''

  if (!id) {
    detail.value = null
    error.value = '商家 ID 无效'
    loading.value = false
    return
  }

  try {
    const d = await adminApi.merchantDetail(id)
    if (seq !== loadSeq) return
    // 连点不同商家时，迟到的旧响应不能覆盖新商家
    if (d?.id != null && String(d.id) !== id) return
    detail.value = d || null
    syncRateInput()
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = errorText(e)
    // 刷新失败时保留已有详情，避免「保存成功但整页清空」
    if (!detail.value) detail.value = null
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function refresh() {
  loadDetail({ silent: !!detail.value })
}

function back() {
  router.push('/admin/merchants')
}

async function saveCommission() {
  if (saving.value) return
  const value = Number(ratePercent.value)
  if (ratePercent.value === null || ratePercent.value === '' || Number.isNaN(value)) {
    ElMessage.warning('请输入 0–100 之间的佣金率百分比')
    return
  }
  if (value < 0 || value > 100) {
    ElMessage.warning('佣金率需在 0%–100% 之间')
    return
  }

  saving.value = true
  try {
    // 页面按百分比输入，提交时换算成 0–1 小数
    await adminApi.updateMerchantCommission(merchantId.value, Number((value / 100).toFixed(4)))
    ElMessage.success('佣金率已保存')
    await loadDetail({ silent: true })
  } catch {
    // 请求层已提示
  } finally {
    saving.value = false
  }
}

async function restoreGlobal() {
  if (saving.value || !hasOverride.value) return
  try {
    await ElMessageBox.confirm(
      `恢复全局后，「${detail.value?.name || '该商家'}」不再使用单店佣金率，`
        + '新账单将按平台全局配置计算；已生成的账单不受影响。确定恢复？',
      '恢复全局佣金率',
      { confirmButtonText: '恢复全局', cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  saving.value = true
  try {
    await adminApi.updateMerchantCommission(merchantId.value, null)
    ElMessage.success('已恢复全局佣金率')
    await loadDetail({ silent: true })
  } catch {
    // 请求层已提示
  } finally {
    saving.value = false
  }
}

watch(() => route.params.id, (value, old) => {
  if (value !== old) {
    detail.value = null
    loadDetail()
  }
})

onMounted(() => loadDetail())
</script>

<template>
  <div class="page">
    <div class="head-top">
      <p class="eyebrow">商家 #{{ route.params.id }}</p>
      <div class="head-actions">
        <button class="btn-ghost" @click="back">← 返回商家列表</button>
        <button class="btn-ghost" :disabled="loading" @click="refresh">刷新</button>
      </div>
    </div>

    <div v-if="error && !loading && !detail" class="load-error panel">
      <p class="load-error-title">商家加载失败</p>
      <p class="load-error-text">{{ error }}</p>
      <button class="btn-primary" :disabled="loading" @click="loadDetail()">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!detail" empty-text="商家不存在或已删除">
      <template v-if="detail">
        <p v-if="error" class="error-bar">
          <span>{{ error }}（详情为上一次结果）</span>
          <button class="btn-text" @click="refresh">重试</button>
        </p>

        <section class="merchant-head panel">
          <h1 class="merchant-title">{{ detail.name }}</h1>
          <p class="merchant-address">{{ detail.address || '—' }}</p>

          <div class="head-pills">
            <span class="status-pill" :class="platformStatus.cls">{{ platformStatus.text }}</span>
            <span class="status-pill" :class="openStatus.cls">{{ openStatus.text }}</span>
            <span class="chip">评分 {{ ratingText(detail.rating) }}</span>
            <span class="chip chip-plain">{{ detail.category || '未分类' }}</span>
          </div>

          <dl class="head-meta">
            <div>
              <dt>电话</dt>
              <dd>{{ detail.phone || '—' }}</dd>
            </div>
            <div>
              <dt>营业时间</dt>
              <dd>{{ detail.businessHours || '—' }}</dd>
            </div>
            <div>
              <dt>入驻时间</dt>
              <dd>{{ fmt(detail.createdAt) }}</dd>
            </div>
            <div>
              <dt>商家 ID</dt>
              <dd>#{{ detail.id }}</dd>
            </div>
          </dl>
        </section>

        <div class="stat-grid">
          <div v-for="s in statItems" :key="s.label" class="stat-cell">
            <span class="stat-label">{{ s.label }}</span>
            <strong class="stat-value" :class="{ 'is-money': s.money }">{{ s.value }}</strong>
            <span v-if="s.note" class="stat-note">{{ s.note }}</span>
          </div>
        </div>

        <section class="commission panel">
          <div class="commission-head">
            <div>
              <h2 class="commission-title">佣金率</h2>
              <p class="commission-sub">用于结算账单的佣金计算，单店覆盖优先于平台全局配置。</p>
            </div>
            <span class="chip" :class="{ 'chip-plain': !hasOverride }">
              {{ hasOverride ? '单店覆盖' : '跟随全局' }}
            </span>
          </div>

          <div class="rate-grid">
            <div class="rate-cell">
              <span class="rate-label">单店覆盖值</span>
              <strong class="rate-value">
                {{ hasOverride ? percentText(detail.commissionRate) : '未设置' }}
              </strong>
              <span class="rate-hint">为空时跟随全局</span>
            </div>
            <div class="rate-cell">
              <span class="rate-label">全局生效值</span>
              <strong class="rate-value">{{ percentText(detail.effectiveCommissionRate) }}</strong>
              <span class="rate-hint">当前实际用于新账单</span>
            </div>
          </div>

          <div class="rate-editor">
            <div class="rate-field">
              <span class="rate-editor-label">设置单店佣金率</span>
              <div class="rate-control">
                <el-input-number v-model="ratePercent" class="rate-input"
                                 :min="0" :max="100" :step="0.5" :precision="2"
                                 :placeholder="ratePlaceholder" :disabled="saving" />
                <span class="rate-unit">%</span>
              </div>
            </div>
            <div class="rate-actions">
              <button class="btn-primary btn-sm" :disabled="saving || ratePercent === null"
                      @click="saveCommission">
                {{ saving ? '保存中…' : '保存佣金率' }}
              </button>
              <button class="btn-ghost btn-sm" :disabled="saving || !hasOverride"
                      @click="restoreGlobal">
                恢复全局
              </button>
            </div>
          </div>

          <p class="rate-tip">
            按百分比输入（0–100），例如 12.5 表示 12.5%，提交时换算为 0–1 小数。
            「恢复全局」会提交 null，让该商家重新使用平台配置。
          </p>
        </section>
      </template>
    </PageState>
  </div>
</template>

<style scoped>
.head-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 20px;
}
.head-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.head-actions .btn-ghost { padding: 8px 16px; }
.head-actions .btn-ghost[disabled] { opacity: .35; cursor: not-allowed; }

.load-error { padding: 48px 28px; text-align: center; }
.load-error-title { margin: 0; font-size: 22px; }
.load-error-text { margin: 8px 0 20px; font-size: 14px; color: var(--ink-mute); }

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

.merchant-head { padding: 28px; }
.merchant-title {
  margin: 0;
  font-size: clamp(30px, 3.8vw, 44px);
  line-height: 1.12;
  letter-spacing: -.01em;
}
.merchant-address {
  margin: 8px 0 0;
  font-size: 15px;
  line-height: 1.7;
  color: var(--ink-mute);
}
.head-pills {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 16px;
}
.head-meta {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 32px;
  margin: 24px 0 0;
  padding-top: 20px;
  border-top: 1px solid var(--line);
}
.head-meta div {
  display: flex;
  align-items: baseline;
  gap: 12px;
  min-width: 0;
}
.head-meta dt {
  flex: 0 0 72px;
  font-size: 13px;
  color: var(--ink-mute);
}
.head-meta dd {
  margin: 0;
  min-width: 0;
  font-size: 14px;
  line-height: 1.7;
  color: var(--ink);
  word-break: break-word;
  font-variant-numeric: tabular-nums;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(132px, 1fr));
  margin-top: 20px;
  border: 2px solid var(--ink);
  background: #fff;
}
.stat-cell {
  padding: 16px 20px;
  background: #fff;
  box-shadow: inset -1px -1px 0 var(--line);
}
.stat-label {
  display: block;
  font-size: 13px;
  color: var(--ink-mute);
  white-space: nowrap;
}
.stat-value {
  display: block;
  margin-top: 8px;
  font-size: 24px;
  font-weight: 800;
  line-height: 1.15;
  letter-spacing: -.02em;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
  word-break: break-all;
}
.stat-value.is-money { font-size: 22px; }
.stat-note {
  display: block;
  margin-top: 4px;
  font-size: 13px;
  color: var(--ink-mute);
}

.commission {
  margin-top: 24px;
  padding: 24px;
}
.commission-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.commission-title { margin: 0; font-size: 22px; }
.commission-sub {
  margin: 8px 0 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
}
.rate-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 1px;
  margin-top: 20px;
  border: 1.5px solid var(--line-2);
  background: var(--line);
}
.rate-cell { padding: 16px 20px; background: #fff; }
.rate-label {
  display: block;
  font-size: 13px;
  color: var(--ink-mute);
}
.rate-value {
  display: block;
  margin-top: 8px;
  font-size: 26px;
  font-weight: 800;
  line-height: 1.1;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.rate-hint {
  display: block;
  margin-top: 6px;
  font-size: 13px;
  color: var(--ink-mute);
}

.rate-editor {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-top: 24px;
  padding-top: 20px;
  border-top: 1px solid var(--line);
}
.rate-field { display: flex; flex-direction: column; gap: 8px; }
.rate-editor-label {
  font-size: 13px;
  color: var(--ink-mute);
}
.rate-control { display: flex; align-items: center; gap: 8px; }
/* 160px 装不下「跟随全局（10%）」这个占位文案，会被 +/− 按钮压住 */
.rate-input { width: 208px; }
.rate-control :deep(.el-input__wrapper) {
  min-height: 40px;
  border-radius: 0;
  background: #fff !important;
  box-shadow: inset 0 0 0 2px var(--ink) !important;
}
.rate-control :deep(.el-input__wrapper.is-focus) {
  box-shadow: inset 0 0 0 2px var(--ink), 0 0 0 3px var(--lime) !important;
}
.rate-unit { font-size: 14px; color: var(--ink-mute); }
.rate-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.rate-actions .btn-sm { padding: 8px 16px; font-size: 14px; }
.rate-actions .btn-ghost[disabled],
.rate-actions .btn-primary[disabled] { opacity: .35; cursor: not-allowed; }
.rate-tip {
  margin: 16px 0 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--ink-mute);
}

@media (max-width: 760px) {
  .merchant-head { padding: 20px; }
  .head-meta { grid-template-columns: 1fr; }
  .rate-grid { grid-template-columns: 1fr; }
  .rate-editor { flex-direction: column; align-items: stretch; }
  .rate-actions .btn-primary,
  .rate-actions .btn-ghost { flex: 1; }
  .head-top { align-items: stretch; }
  .head-actions { width: 100%; }
  .head-actions .btn-ghost { flex: 1; padding: 8px; white-space: nowrap; }
}
</style>
