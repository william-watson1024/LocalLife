<script setup>
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api } from '../../api'
import { auth } from '../../store/auth'
import VoucherCard from '../VoucherCard.vue'
import { formatTime } from './agentFormat'

const props = defineProps({ orderNo: { type: String, required: true } })
const voucher = ref(null)
const loading = ref(false)
const error = ref('')
let requestSeq = 0
let disposed = false
let refreshTimer = null

async function load() {
  const currentSeq = ++requestSeq
  const token = auth.token
  voucher.value = null
  error.value = ''
  loading.value = false
  if (disposed || !token || !props.orderNo || document.hidden) return
  loading.value = true
  try {
    // 每次展示都走本人券接口；不从历史文字或 localStorage 读券码。
    const data = await api.voucher(props.orderNo)
    if (disposed || currentSeq !== requestSeq || auth.token !== token) return
    if (![20, 60].includes(data?.status)) {
      error.value = '这张到店券当前不可使用'
      return
    }
    voucher.value = data
  } catch (e) {
    if (disposed || currentSeq !== requestSeq || auth.token !== token) return
    error.value = e?.unauthorized ? '登录已过期，请重新登录' : (e?.message || '券码加载失败，请重试')
  } finally {
    if (!disposed && currentSeq === requestSeq) loading.value = false
  }
}

function onVisibilityChange() {
  // 切回页面必须重新取状态；后台时立即清除展示及在途响应。
  load()
}

watch(() => [props.orderNo, auth.token], load, { immediate: true })
onMounted(() => {
  document.addEventListener('visibilitychange', onVisibilityChange)
  window.addEventListener('focus', load)
  // 券卡停留期间同步核销/退款状态，服务端核销仍以即时状态为准。
  refreshTimer = window.setInterval(load, 30000)
})
onBeforeUnmount(() => {
  disposed = true
  requestSeq += 1
  voucher.value = null
  window.clearInterval(refreshTimer)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  window.removeEventListener('focus', load)
})
</script>

<template>
  <section class="agent-voucher-card" aria-live="polite">
    <VoucherCard v-if="voucher" :voucher="voucher" />
    <p v-if="voucher?.paidAt" class="agent-voucher-meta">购买时间：{{ formatTime(voucher.paidAt) }}</p>
    <p v-if="voucher?.verifiedAt" class="agent-voucher-meta">已使用，核销时间：{{ formatTime(voucher.verifiedAt) }}</p>
    <p v-if="loading" class="agent-voucher-meta">正在查询最新券码…</p>
    <p v-else-if="error" class="agent-voucher-error" role="alert">{{ error }}</p>
    <button v-if="!loading" type="button" class="agent-link-btn" @click="load">
      {{ error ? '重试' : '刷新券状态' }}
    </button>
  </section>
</template>

<style scoped>
.agent-voucher-card { min-width: 0; }
.agent-voucher-meta,
.agent-voucher-error {
  margin: 8px 0;
  font-size: 13px;
  line-height: 1.7;
}
.agent-voucher-meta { color: var(--ink-mute); }
.agent-voucher-error { color: var(--danger); }
.agent-link-btn {
  margin: 0;
  padding: 4px 0;
  border: 0;
  background: none;
  color: var(--ink);
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: 600;
  text-decoration: underline;
  text-decoration-color: var(--lime);
  text-decoration-thickness: 2px;
  text-underline-offset: 3px;
  cursor: pointer;
}
.agent-voucher-card :deep(.voucher) { padding: 16px 12px; }
.agent-voucher-card :deep(.voucher-code) { font-size: clamp(24px, 6vw, 32px); }
.agent-voucher-card :deep(.voucher-code-row) { gap: 8px; }
</style>
