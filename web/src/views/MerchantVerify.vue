<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)

const codeInput = ref('')
const loadingPreview = ref(false)
const verifying = ref(false)
const current = ref(null)

const today = ref([])
const todayLoading = ref(false)

/* 每次预览一个序号：输入一变就 ++，在途响应回来时序号对不上就丢弃。
   只靠「输入是否等于请求码」不够——改了又改回来时，两次请求会互相覆盖。 */
let previewSeq = 0

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

function codeText(code) {
  const s = String(code || '')
  return /^\d{8}$/.test(s) ? s.slice(0, 4) + ' ' + s.slice(4) : s
}

// 只留数字并封顶 8 位：粘贴「1234 5678」也能直接用
function onCodeInput(v) {
  const next = String(v || '').replace(/\D/g, '').slice(0, 8)
  if (next === codeInput.value) return

  codeInput.value = next
  // 输入一变旧预览立刻作废：卡片清掉、在途响应作废、按钮恢复可查，
  // 免得用户看着 A 的预览去核销刚输入的 B。
  previewSeq++
  current.value = null
  loadingPreview.value = false
}

async function loadToday() {
  todayLoading.value = true
  try {
    today.value = (await merchantApi.today()) || []
  } catch {
    today.value = []
  } finally {
    todayLoading.value = false
  }
}

async function preview() {
  if (loadingPreview.value) return
  const code = codeInput.value
  if (!/^\d{8}$/.test(code)) return ElMessage.warning('请输入 8 位券码')

  const seq = ++previewSeq
  loadingPreview.value = true
  current.value = null
  try {
    const res = await merchantApi.preview(code)
    // 响应回来时输入可能已经改了：只接受仍然对应当前输入的这一次
    if (seq !== previewSeq || codeInput.value !== code) return
    current.value = res
  } catch {
    // 不存在 / 非本店 / 状态不可核销：后端已经给出可读提示，这里只清掉旧预览
    if (seq === previewSeq) current.value = null
  } finally {
    if (seq === previewSeq) loadingPreview.value = false
  }
}

async function verify() {
  if (!current.value || verifying.value || current.value.alreadyVerified) return

  const code = codeInput.value
  // 双保险：正常情况下卡片只会在输入与券码一致时出现，这里再挡一次
  if (current.value.voucherCode !== code) {
    current.value = null
    return ElMessage.warning('券码已修改，请重新查询')
  }

  verifying.value = true
  try {
    const res = await merchantApi.verify(code)
    if (codeInput.value === code) {
      // 接口的 alreadyVerified 说的是「这次调用之前是否已核销」，
      // 首次核销返回 false；卡片此刻已经是核销后的状态，要本地切成 true，收起确认按钮。
      current.value = { ...res, alreadyVerified: true }
    }
    if (res.alreadyVerified) ElMessage.info('该券已核销过')
    else ElMessage.success('核销成功')
    await loadToday()
  } catch { /* 已提示 */ } finally {
    verifying.value = false
  }
}

onMounted(() => {
  if (loggedIn.value) loadToday()
})
</script>

<template>
  <MerchantShell>
    <MerchantLogin v-if="!loggedIn" @success="loadToday" />

    <template v-else>
      <header class="mv-head">
        <p class="eyebrow">到店核销</p>
        <h1 class="mv-title">核销到店券</h1>
        <p class="mv-sub">输入顾客出示的 8 位券码，先核对券信息，再确认核销。</p>
      </header>

      <div class="mv-search">
        <el-input :model-value="codeInput" maxlength="8" size="large"
                  placeholder="输入 8 位券码" @update:model-value="onCodeInput"
                  @keyup.enter="preview" />
        <button type="button" class="btn-primary mv-search-btn" :disabled="loadingPreview" @click="preview">
          {{ loadingPreview ? '查询中…' : '查询' }}
        </button>
      </div>
      <p class="mv-hint">查询不会消耗券；确认核销后不可撤销。</p>

      <article v-if="current" class="mv-card" :class="{ 'is-used': current.alreadyVerified }">
        <div class="mv-card-top">
          <span class="status-pill" :class="current.alreadyVerified ? 'status-60' : 'status-20'">
            {{ current.alreadyVerified ? '已核销' : '待核销' }}
          </span>
          <span class="mv-code">{{ codeText(current.voucherCode) }}</span>
        </div>

        <h2 class="mv-product">
          {{ current.productTitle }}
          <span class="mv-qty">× {{ current.quantity }}</span>
        </h2>

        <dl class="mv-facts">
          <div>
            <dt>实付</dt>
            <dd><span class="mv-amount">¥{{ Number(current.payAmount).toFixed(2) }}</span></dd>
          </div>
          <div>
            <dt>支付时间</dt>
            <dd class="mv-time">{{ fmt(current.paidAt) }}</dd>
          </div>
          <div>
            <dt>核销时间</dt>
            <dd class="mv-time">{{ fmt(current.verifiedAt) }}</dd>
          </div>
        </dl>

        <button v-if="!current.alreadyVerified" type="button" class="btn-primary mv-confirm"
                :disabled="verifying" @click="verify">
          {{ verifying ? '核销中…' : '确认核销' }}
        </button>
        <p v-else class="mv-done">该券已核销，请勿重复使用。</p>
      </article>

      <section class="mv-today">
        <div class="mv-today-head">
          <h2 class="mv-today-title">今日核销</h2>
          <span class="mv-today-count">{{ today.length }} 笔</span>
          <button type="button" class="btn-ghost btn-sm mv-refresh" @click="loadToday">刷新</button>
        </div>

        <PageState :loading="todayLoading" :empty="!today.length" empty-text="今天还没有核销记录">
          <div class="mv-list panel">
            <article v-for="r in today" :key="r.orderNo" class="mv-row">
              <div class="mv-row-main">
                <p class="mv-row-title">
                  {{ r.productTitle }}
                  <span class="mv-row-qty">× {{ r.quantity }}</span>
                </p>
                <p class="mv-row-meta">
                  <span class="mv-row-code">{{ codeText(r.voucherCode) }}</span>
                  <span class="mv-row-sep">·</span>
                  <span class="mv-row-time">{{ fmt(r.verifiedAt) }}</span>
                </p>
              </div>
              <span class="mv-row-amount">¥{{ Number(r.payAmount).toFixed(2) }}</span>
            </article>
          </div>
        </PageState>
      </section>
    </template>
  </MerchantShell>
</template>

<style scoped>
.mv-head { padding: 8px 0 0; }
.mv-title {
  margin: 16px 0 0;
  font-size: clamp(30px, 5vw, 42px);
  line-height: 1.15;
  letter-spacing: .02em;
}
.mv-sub {
  margin: 12px 0 0;
  max-width: 560px;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
}

/* ---------- 券码查询 ---------- */
.mv-search {
  display: flex;
  gap: 8px;
  align-items: stretch;
  margin-top: 24px;
}
.mv-search .el-input { flex: 1 1 auto; min-width: 0; }
.mv-search :deep(.el-input__wrapper) {
  min-height: 64px;
  box-shadow: inset 0 0 0 2px var(--ink) !important;
}
.mv-search :deep(.el-input__wrapper.is-focus) {
  box-shadow: inset 0 0 0 2px var(--ink), 0 0 0 3px var(--lime) !important;
}
.mv-search :deep(.el-input__inner) {
  height: 60px;
  font-size: 24px;
  font-weight: 700;
  letter-spacing: .14em;
  font-variant-numeric: tabular-nums;
}
.mv-search :deep(.el-input__inner)::placeholder {
  font-size: 16px;
  font-weight: 400;
  letter-spacing: .02em;
}
.mv-search-btn {
  flex: 0 0 auto;
  min-width: 136px;
  padding: 0 32px;
  font-size: 17px;
  font-weight: 700;
  letter-spacing: .1em;
}
.mv-hint {
  margin: 12px 0 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
}

/* ---------- 查询结果：2px 黑描边票据卡 ---------- */
.mv-card {
  margin-top: 24px;
  padding: 24px;
  border: 2px solid var(--ink);
  background: #fff;
}
.mv-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 16px;
  border-bottom: 1.5px solid var(--line);
}
.mv-code {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 24px;
  font-weight: 700;
  letter-spacing: .16em;
  font-variant-numeric: tabular-nums;
  color: var(--ink);
  white-space: nowrap;
}
.mv-product {
  margin: 20px 0 0;
  font-size: 20px;
  line-height: 1.4;
  letter-spacing: .01em;
}
.mv-qty {
  margin-left: 8px;
  font-family: var(--font-sans);
  font-size: 15px;
  font-weight: 600;
  color: var(--ink-mute);
  white-space: nowrap;
}
.mv-facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 16px;
  margin: 20px 0 0;
}
.mv-facts dt {
  font-size: 12px;
  letter-spacing: .1em;
  color: var(--ink-mute);
}
.mv-facts dd { margin: 8px 0 0; font-size: 14px; color: var(--ink); }
.mv-facts .mv-time {
  font-variant-numeric: tabular-nums;
  line-height: 1.7;
  color: var(--ink-soft);
}
/* 实付：荧光绿色块上的大数字，全页只此一处铺绿 */
.mv-amount {
  display: inline-block;
  padding: 0 8px;
  background: var(--lime);
  font-size: 26px;
  font-weight: 800;
  line-height: 1.5;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
}
.mv-card.is-used { background: var(--ink-3); }
.mv-card.is-used .mv-code { color: var(--ink-mute); }
.mv-card.is-used .mv-amount { background: var(--ink-4); color: var(--ink-mute); }

.mv-confirm {
  width: 100%;
  margin-top: 24px;
  padding: 16px 24px;
  font-size: 17px;
  letter-spacing: .1em;
}
.mv-done {
  margin: 24px 0 0;
  padding: 16px;
  border: 1.5px solid var(--line-2);
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-soft);
  text-align: center;
}

/* ---------- 今日核销 ---------- */
.mv-today { margin-top: 40px; }
.mv-today-head {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
}
.mv-today-title {
  margin: 0;
  font-size: 22px;
  line-height: 1.3;
}
.mv-today-count {
  padding: 2px 8px;
  background: var(--lime);
  font-size: 14px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  line-height: 1.6;
  color: var(--ink);
  white-space: nowrap;
}
.mv-refresh { margin-left: auto; }

.mv-list { background: #fff; }
.mv-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 20px;
  border-bottom: 1.5px solid var(--line);
}
.mv-row:last-child { border-bottom: none; }
.mv-row-main { min-width: 0; }
.mv-row-title {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  line-height: 1.5;
  color: var(--ink);
  overflow-wrap: anywhere;
}
.mv-row-qty {
  margin-left: 8px;
  font-size: 14px;
  font-weight: 600;
  color: var(--ink-mute);
  white-space: nowrap;
}
.mv-row-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--ink-mute);
}
.mv-row-code {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-variant-numeric: tabular-nums;
  letter-spacing: .06em;
  color: var(--ink-soft);
}
.mv-row-time { font-variant-numeric: tabular-nums; }
.mv-row-sep { color: var(--line-2); }
.mv-row-amount {
  flex: 0 0 auto;
  font-size: 20px;
  font-weight: 800;
  line-height: 1.4;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
  color: var(--ink);
  white-space: nowrap;
}

/* PageState 是共享组件，这里只兜底它旧的金色发光菱形（建议 lead 在 PageState 统一改成空心墨黑菱形） */
:deep(.empty-mark) {
  border: 1.5px solid var(--ink);
  background: transparent;
  box-shadow: none;
  opacity: 1;
}

@media (max-width: 560px) {
  .mv-search { flex-direction: column; }
  .mv-search-btn { min-height: 56px; width: 100%; }
  .mv-search :deep(.el-input__wrapper) { min-height: 56px; }
  .mv-search :deep(.el-input__inner) { height: 52px; font-size: 22px; }
  .mv-card { padding: 16px; }
  .mv-code { font-size: 20px; letter-spacing: .1em; }
  .mv-product { font-size: 18px; }
  .mv-row { padding: 16px; }
  .mv-row-amount { font-size: 18px; }
  .mv-today-head { flex-wrap: wrap; }
  .mv-refresh { margin-left: auto; }
}
</style>
