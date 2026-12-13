<script setup>
import { computed } from 'vue'
import { ElMessage } from 'element-plus'

const props = defineProps({
  voucher: { type: Object, required: true }
})

const verified = computed(() => !!props.voucher.verifiedAt)
const hasCode = computed(() => !!props.voucher.voucherCode)
const statusText = computed(() => (verified.value ? '已核销' : hasCode.value ? '待使用' : '暂无券码'))
const statusClass = computed(() => (verified.value ? 'is-used' : hasCode.value ? 'is-ready' : 'is-empty'))

const codeText = computed(() => {
  const raw = String(props.voucher.voucherCode || '')
  return raw.length === 8 ? raw.slice(0, 4) + ' ' + raw.slice(4) : raw
})

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')

async function copyCode() {
  if (!props.voucher.voucherCode) return
  try {
    await navigator.clipboard.writeText(props.voucher.voucherCode)
    ElMessage.success('券码已复制')
  } catch {
    ElMessage.warning('复制失败，请手动选择券码复制')
  }
}
</script>

<template>
  <section class="voucher" :class="{ 'is-used': verified }">
    <header class="voucher-head">
      <span class="voucher-stamp">到店券</span>
      <span class="voucher-status" :class="statusClass">{{ statusText }}</span>
    </header>

    <div v-if="hasCode" class="voucher-code-area">
      <p class="voucher-label">券码</p>
      <div class="voucher-code-row">
        <span class="voucher-code" data-testid="voucher-code">{{ codeText }}</span>
        <button type="button" class="voucher-copy" @click="copyCode">复制</button>
      </div>
    </div>
    <div v-else class="voucher-code-empty">
      <p>这张订单没有券码</p>
      <span>凭订单号到店核销</span>
    </div>

    <div class="voucher-tear" aria-hidden="true"></div>

    <div class="voucher-summary">
      <span class="voucher-product">{{ voucher.productTitle }} × {{ voucher.quantity }}</span>
      <span class="voucher-amount"><small>¥</small>{{ Number(voucher.payAmount).toFixed(2) }}</span>
    </div>

    <div class="voucher-merchant">
      <p class="voucher-merchant-name">{{ voucher.merchantName }}</p>
      <p class="voucher-line">{{ voucher.merchantAddress || '地址以门店为准' }}</p>
      <p class="voucher-line">
        电话
        <a v-if="voucher.merchantPhone" :href="'tel:' + voucher.merchantPhone">{{ voucher.merchantPhone }}</a>
        <span v-else>—</span>
        <span class="voucher-sep">·</span>
        营业时间 {{ voucher.businessHours || '以门店为准' }}
      </p>
    </div>

    <p v-if="voucher.usageNote" class="voucher-usage">
      <span class="voucher-usage-tag">使用说明</span>{{ voucher.usageNote }}
    </p>

    <p v-if="verified" class="voucher-verified-at">核销时间 {{ fmt(voucher.verifiedAt) }}</p>
  </section>
</template>

<style scoped>
/* 白底黑边的到店券：白页面、对话框、深色助手抽屉里都能立住 */
.voucher {
  --voucher-mono: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, "Liberation Mono", monospace;
  position: relative;
  margin-top: 22px;
  padding: 0;
  text-align: left;
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--ink-1);
  overflow: hidden;
  color: var(--ink);
}

/* ---------- 券头 ---------- */
.voucher-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 16px 20px 0;
}
.voucher-stamp {
  display: inline-block;
  padding: 3px 10px;
  background: var(--ink);
  color: #fff;
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: 700;
  letter-spacing: .08em;
  line-height: 1.6;
}
.voucher-status {
  display: inline-flex;
  align-items: center;
  flex: 0 0 auto;
  padding: 2px 9px;
  border: 1.5px solid var(--ink);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .02em;
  line-height: 1.6;
}
.voucher-status.is-ready { background: var(--lime); color: var(--ink); }
.voucher-status.is-used { background: var(--ink-4); border-color: var(--line-2); color: var(--ink-mute); }
.voucher-status.is-empty { border-color: var(--line-2); color: var(--ink-mute); }

/* ---------- 券码 ---------- */
.voucher-code-area { padding: 16px 20px 0; }
.voucher-label {
  margin: 0 0 6px;
  font-size: 12px;
  letter-spacing: .08em;
  color: var(--ink-mute);
}
.voucher-code-row {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}
.voucher-code {
  font-family: var(--voucher-mono);
  font-size: clamp(28px, 7vw, 38px);
  font-weight: 700;
  line-height: 1.1;
  letter-spacing: .06em;
  color: var(--ink);
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
.voucher-copy {
  flex: 0 0 auto;
  padding: 6px 14px;
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--ink);
  color: #fff;
  font-family: var(--font-sans);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .04em;
  cursor: pointer;
  transition: background .16s ease, color .16s ease;
}
.voucher-copy:hover { background: var(--lime); color: var(--ink); }

.voucher-code-empty {
  margin: 16px 20px 0;
  padding: 14px 12px;
  border: 2px dashed var(--line-2);
  text-align: center;
}
.voucher-code-empty p {
  margin: 0;
  color: var(--ink-soft);
  font-size: 14px;
  font-weight: 700;
}
.voucher-code-empty span {
  display: block;
  margin-top: 4px;
  color: var(--ink-mute);
  font-size: 12px;
  line-height: 1.7;
}

/* ---------- 撕口 ---------- */
.voucher-tear {
  position: relative;
  margin-top: 16px;
  border-top: 2px dashed var(--ink);
}
.voucher-tear::before,
.voucher-tear::after {
  content: "";
  position: absolute;
  top: -9px;
  width: 16px;
  height: 16px;
  border: 2px solid var(--ink);
  border-radius: 50%;
  background: var(--ink-1);
}
.voucher-tear::before { left: -10px; }
.voucher-tear::after { right: -10px; }

/* ---------- 订单摘要 ---------- */
.voucher-summary {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 14px;
  padding: 14px 20px 0;
}
.voucher-product {
  min-width: 0;
  font-size: 14px;
  line-height: 1.7;
  color: var(--ink-soft);
}
.voucher-amount {
  flex: 0 0 auto;
  font-family: var(--font-sans);
  font-size: 24px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.02em;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.voucher-amount small { margin-right: 2px; font-size: 13px; font-weight: 700; }

/* ---------- 门店 ---------- */
.voucher-merchant {
  margin: 16px 20px 0;
  padding-top: 14px;
  border-top: 1px solid var(--line);
}
.voucher-merchant-name {
  margin: 0 0 6px;
  font-family: var(--font-display);
  font-size: 16px;
  font-weight: 700;
  letter-spacing: 0;
  color: var(--ink);
}
.voucher-line {
  margin: 4px 0 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--ink-soft);
  word-break: break-word;
}
.voucher-line a {
  color: var(--ink);
  text-decoration: underline;
  text-decoration-thickness: 1px;
  text-underline-offset: 3px;
}
.voucher-line a:hover { background: var(--lime); }
.voucher-sep { margin: 0 6px; color: var(--ink-mute); }

/* ---------- 使用说明 ---------- */
.voucher-usage {
  margin: 16px 20px 0;
  padding: 10px 12px;
  border-left: 4px solid var(--lime);
  background: var(--ink-3);
  font-size: 13px;
  line-height: 1.85;
  color: var(--ink-soft);
}
.voucher-usage-tag {
  display: inline-block;
  margin-right: 8px;
  padding: 0 6px;
  border: 1.5px solid var(--ink);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: .02em;
  color: var(--ink);
  vertical-align: 1px;
}

.voucher-verified-at {
  margin: 12px 20px 16px;
  font-size: 12px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.voucher:not(.is-used) .voucher-verified-at { margin-bottom: 16px; }
.voucher.is-used .voucher-code { color: var(--ink-mute); }

/* 顶部有 padding 的元素之外，底部统一留白 */
.voucher > :last-child { margin-bottom: 16px; }
.voucher > .voucher-usage:last-child { margin-bottom: 18px; }

@media (max-width: 520px) {
  .voucher { margin-top: 18px; }
  .voucher-head { padding: 14px 16px 0; }
  .voucher-code-area { padding: 14px 16px 0; }
  .voucher-code-empty { margin: 14px 16px 0; }
  .voucher-summary { padding: 12px 16px 0; }
  .voucher-merchant { margin: 14px 16px 0; }
  .voucher-usage { margin: 14px 16px 0; }
  .voucher-verified-at { margin: 12px 16px 14px; }
  .voucher-code { letter-spacing: .04em; }
}
</style>
