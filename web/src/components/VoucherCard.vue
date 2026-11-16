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

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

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
      <div>
        <p class="voucher-eyebrow">Voucher</p>
        <h3 class="voucher-title">到店券</h3>
      </div>
      <span class="voucher-status" :class="statusClass">
        <i class="voucher-dot"></i>{{ statusText }}
      </span>
    </header>

    <div class="voucher-code-area">
      <template v-if="voucher.voucherCode">
        <p class="voucher-label">券码</p>
        <div class="voucher-code-row">
          <span class="voucher-code">{{ codeText }}</span>
          <button type="button" class="voucher-copy" @click="copyCode">复制</button>
        </div>
      </template>
      <div v-else class="voucher-code-empty">
        <p>历史订单暂无券码</p>
        <span>券码功能上线前的订单不补发</span>
      </div>
    </div>

    <div class="voucher-tear"></div>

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

    <p class="voucher-usage">
      <span class="voucher-usage-tag">使用说明</span>{{ voucher.usageNote }}
    </p>

    <p v-if="verified" class="voucher-verified-at">核销时间 {{ fmt(voucher.verifiedAt) }}</p>
  </section>
</template>

<style scoped>
.voucher {
  --voucher-mono: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, "Liberation Mono", monospace;
  position: relative;
  margin-top: 22px;
  padding: 20px 20px 18px;
  text-align: left;
  border: 1px dashed var(--line-2);
  border-radius: var(--r-md);
  background:
    radial-gradient(340px 160px at 100% 0, rgba(217, 182, 78, .10), transparent 70%),
    linear-gradient(180deg, rgba(217, 182, 78, .05), rgba(5, 5, 6, .18));
  overflow: hidden;
}

.voucher-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}
.voucher-eyebrow {
  margin: 0;
  font-size: 9px;
  letter-spacing: .3em;
  text-transform: uppercase;
  color: var(--gold-3);
  opacity: .8;
}
.voucher-title {
  margin: 6px 0 0;
  font-size: 17px;
  letter-spacing: .12em;
}

.voucher-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex: 0 0 auto;
  padding: 4px 12px;
  border-radius: 999px;
  border: 1px solid var(--line-2);
  font-size: 11px;
  letter-spacing: .1em;
}
.voucher-status.is-ready { color: var(--gold-4); background: rgba(217, 182, 78, .10); }
.voucher-status.is-used { color: var(--text-3); border-color: rgba(255, 255, 255, .10); background: rgba(255, 255, 255, .03); }
.voucher-status.is-empty { color: var(--text-3); border-color: rgba(255, 255, 255, .10); background: rgba(255, 255, 255, .03); }
.voucher-dot {
  width: 5px;
  height: 5px;
  transform: rotate(45deg);
  background: currentColor;
}

.voucher-code-area { margin-top: 20px; }
.voucher-label {
  margin: 0 0 8px;
  font-size: 10px;
  letter-spacing: .24em;
  color: var(--text-3);
}
.voucher-code-row {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}
.voucher-code {
  font-family: var(--voucher-mono);
  font-size: clamp(30px, 7.2vw, 42px);
  line-height: 1.05;
  letter-spacing: .08em;
  color: var(--gold-5);
  text-shadow: 0 0 24px rgba(217, 182, 78, .28);
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
.voucher-copy {
  flex: 0 0 auto;
  padding: 6px 14px;
  border-radius: 999px;
  border: 1px solid var(--line-2);
  background: rgba(201, 162, 39, .07);
  color: var(--gold-4);
  font-size: 11.5px;
  letter-spacing: .1em;
  cursor: pointer;
  transition: background .2s ease, border-color .2s ease;
}
.voucher-copy:hover { background: rgba(201, 162, 39, .14); border-color: var(--gold-3); }

.voucher-code-empty {
  margin: 0;
  padding: 14px 12px;
  border: 1px dashed rgba(255, 255, 255, .12);
  border-radius: 10px;
  text-align: center;
}
.voucher-code-empty p {
  margin: 0;
  color: var(--text-2);
  font-size: 13px;
  letter-spacing: .06em;
}
.voucher-code-empty span {
  display: block;
  margin-top: 6px;
  color: var(--text-3);
  font-size: 11.5px;
  letter-spacing: .04em;
}

.voucher-tear {
  position: relative;
  margin: 20px -20px 16px;
  border-top: 1px dashed var(--line-2);
}
.voucher-tear::before,
.voucher-tear::after {
  content: "";
  position: absolute;
  top: -8px;
  width: 14px;
  height: 14px;
  border-radius: 50%;
  background: var(--ink-2);
  border: 1px dashed var(--line-2);
}
.voucher-tear::before { left: -8px; }
.voucher-tear::after { right: -8px; }

.voucher-summary {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 14px;
}
.voucher-product {
  min-width: 0;
  font-size: 13.5px;
  line-height: 1.7;
  color: var(--text-1);
  letter-spacing: .03em;
}
.voucher-amount {
  flex: 0 0 auto;
  font-family: var(--font-serif);
  font-size: 22px;
  line-height: 1;
  color: var(--gold-4);
}
.voucher-amount small { margin-right: 2px; font-size: 12px; opacity: .8; }

.voucher-merchant {
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px solid rgba(196, 158, 58, .12);
}
.voucher-merchant-name {
  margin: 0 0 8px;
  font-family: var(--font-serif);
  font-size: 14.5px;
  letter-spacing: .04em;
  color: var(--text-1);
}
.voucher-line {
  margin: 5px 0 0;
  font-size: 12px;
  line-height: 1.8;
  color: var(--text-2);
  word-break: break-word;
}
.voucher-line a {
  color: var(--gold-4);
  text-decoration: none;
  border-bottom: 1px dotted var(--line-2);
}
.voucher-sep { margin: 0 7px; color: var(--text-3); }

.voucher-usage {
  margin: 16px 0 0;
  padding: 10px 12px;
  border-radius: 10px;
  background: rgba(255, 255, 255, .03);
  font-size: 11.5px;
  line-height: 1.9;
  color: var(--text-3);
}
.voucher-usage-tag {
  display: inline-block;
  margin-right: 8px;
  padding: 1px 6px;
  border: 1px solid var(--line-2);
  border-radius: 4px;
  font-size: 10px;
  letter-spacing: .08em;
  color: var(--gold-4);
}

.voucher-verified-at {
  margin: 12px 0 0;
  font-size: 11px;
  letter-spacing: .06em;
  color: var(--text-3);
}

.voucher.is-used .voucher-code {
  color: var(--text-3);
  text-shadow: none;
}

@media (max-width: 520px) {
  .voucher { margin-top: 18px; padding: 16px 15px 15px; }
  .voucher-code { letter-spacing: .05em; }
  .voucher-tear { margin-left: -15px; margin-right: -15px; }
}
</style>
