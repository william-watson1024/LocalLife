<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi } from '../api'
import PageState from '../components/PageState.vue'

const route = useRoute()
const router = useRouter()

const PLATFORM_STATUS = {
  0: { text: '已停用', cls: 'is-off' },
  1: { text: '正常', cls: 'is-on' }
}

const OPEN_STATUS = {
  0: { text: '待开业', cls: 'is-pending' },
  1: { text: '营业中', cls: 'is-on' },
  2: { text: '停业', cls: 'is-closed' }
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
    { label: 'GMV', value: moneyText(d.gmv), money: true },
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
    <div class="head-actions">
      <button class="btn-ghost btn-sm" @click="back">← 返回商家列表</button>
      <button class="btn-ghost btn-sm" :disabled="loading" @click="refresh">刷新</button>
    </div>

    <div v-if="error && !loading && !detail" class="load-error panel">
      <p class="load-error-title">商家加载失败</p>
      <p class="load-error-text">{{ error }}</p>
      <button class="btn-gold" :disabled="loading" @click="loadDetail()">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!detail" empty-text="商家不存在或已删除">
      <template v-if="detail">
        <p v-if="error" class="error-bar">
          <span>{{ error }}（详情为上一次结果）</span>
          <button class="btn-text" @click="refresh">重试</button>
        </p>

        <section class="merchant-head panel">
          <p class="eyebrow">Merchant #{{ detail.id }}</p>
          <h1 class="merchant-title">{{ detail.name }}</h1>

          <div class="head-pills">
            <span class="status-pill" :class="platformStatus.cls">{{ platformStatus.text }}</span>
            <span class="status-pill" :class="openStatus.cls">{{ openStatus.text }}</span>
            <span class="chip">评分 {{ ratingText(detail.rating) }}</span>
            <span class="chip chip-plain">{{ detail.category || '未分类' }}</span>
          </div>

          <dl class="head-meta">
            <div>
              <dt>地址</dt>
              <dd>{{ detail.address || '—' }}</dd>
            </div>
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
              <button class="btn-gold btn-sm" :disabled="saving || ratePercent === null"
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
.head-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.head-actions .btn-ghost[disabled] { opacity: .4; cursor: not-allowed; }

.load-error { padding: 44px 28px; text-align: center; }
.load-error-title {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 20px;
  letter-spacing: .06em;
}
.load-error-text { margin: 10px 0 20px; font-size: 12.5px; color: var(--text-3); }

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

.merchant-head { padding: 26px 28px; }
.merchant-title {
  margin: 12px 0 16px;
  font-size: clamp(26px, 3.6vw, 40px);
  line-height: 1.2;
  letter-spacing: .04em;
}
.head-pills {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 20px;
}
.head-meta {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 28px;
  margin: 0;
}
.head-meta div {
  display: flex;
  align-items: baseline;
  gap: 12px;
  min-width: 0;
}
.head-meta dt {
  flex: 0 0 64px;
  font-size: 10.5px;
  letter-spacing: .12em;
  color: var(--text-3);
}
.head-meta dd {
  margin: 0;
  min-width: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--text-2);
  word-break: break-word;
}

.status-pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 11.5px;
  letter-spacing: .04em;
  border: 1px solid var(--line-2);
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
.status-pill.is-pending {
  color: var(--gold-4);
  background: rgba(217, 182, 78, .08);
  border-color: rgba(217, 182, 78, .28);
}
.status-pill.is-closed {
  color: var(--text-3);
  background: rgba(255, 255, 255, .03);
  border-color: rgba(255, 255, 255, .08);
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-top: 18px;
}
.stat-cell {
  padding: 16px 18px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: rgba(255, 255, 255, .02);
}
.stat-label {
  display: block;
  font-size: 10.5px;
  letter-spacing: .12em;
  color: var(--text-3);
  white-space: nowrap;
}
.stat-value {
  display: block;
  margin-top: 8px;
  font-family: var(--font-serif);
  font-size: 22px;
  line-height: 1.15;
  color: var(--gold-4);
  word-break: break-all;
}
.stat-value.is-money { font-size: 20px; }
.stat-note {
  display: block;
  margin-top: 5px;
  font-size: 11px;
  color: var(--text-3);
}

.commission {
  margin-top: 24px;
  padding: 22px 24px;
}
.commission-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}
.commission-title { margin: 0; font-size: 17px; letter-spacing: .04em; }
.commission-sub {
  margin: 7px 0 0;
  font-size: 12px;
  line-height: 1.8;
  color: var(--text-3);
}
.rate-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin-top: 18px;
}
.rate-cell {
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: rgba(255, 255, 255, .02);
}
.rate-label {
  display: block;
  font-size: 10.5px;
  letter-spacing: .12em;
  color: var(--text-3);
}
.rate-value {
  display: block;
  margin-top: 8px;
  font-family: var(--font-serif);
  font-size: 24px;
  line-height: 1.1;
  color: var(--text-1);
}
.rate-hint {
  display: block;
  margin-top: 5px;
  font-size: 11px;
  color: var(--text-3);
}

.rate-editor {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-top: 20px;
  padding-top: 18px;
  border-top: 1px solid var(--line);
}
.rate-field { display: flex; flex-direction: column; gap: 8px; }
.rate-editor-label {
  font-size: 10.5px;
  letter-spacing: .12em;
  color: var(--text-3);
}
.rate-control { display: flex; align-items: center; gap: 8px; }
/* 160px 装不下「跟随全局（10%）」这个占位文案，会被 +/− 按钮压住 */
.rate-input { width: 210px; }
.rate-unit { font-size: 13px; color: var(--text-2); }
.rate-actions { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.rate-actions .btn-ghost[disabled],
.rate-actions .btn-gold[disabled] { opacity: .4; cursor: not-allowed; }
.rate-tip {
  margin: 16px 0 0;
  font-size: 11.5px;
  line-height: 1.8;
  color: var(--text-3);
}

@media (max-width: 900px) {
  .head-meta { grid-template-columns: 1fr; }
  .stat-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 620px) {
  .stat-grid { grid-template-columns: 1fr; }
  .rate-grid { grid-template-columns: 1fr; }
  .rate-editor { flex-direction: column; align-items: stretch; }
  .rate-actions .btn-gold, .rate-actions .btn-ghost { flex: 1; }
}
</style>
