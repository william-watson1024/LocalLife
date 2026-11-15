<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const route = useRoute()
const router = useRouter()

const loading = ref(true)
const paying = ref(false)
const order = ref(null)
const now = ref(Date.now())
let timer = null

const remains = computed(() => {
  if (!order.value?.payDeadline) return 0
  const deadline = new Date(String(order.value.payDeadline)).getTime()
  return Math.max(0, Math.floor((deadline - now.value) / 1000))
})

const expired = computed(() => order.value?.status === 10 && remains.value <= 0)

const timeText = computed(() => {
  const m = String(Math.floor(remains.value / 60)).padStart(2, '0')
  const s = String(remains.value % 60).padStart(2, '0')
  return m + ':' + s
})

const statusText = { 10: '待支付', 20: '已支付', 30: '已取消', 40: '已超时', 50: '异常' }

async function load() {
  loading.value = true
  try {
    order.value = await api.order(route.params.orderNo)
  } catch (e) {
    order.value = null
  } finally {
    loading.value = false
  }
}

async function pay() {
  if (paying.value || expired.value) return
  paying.value = true
  try {
    const res = await api.mockConfirm(order.value.orderNo)
    if (res && res.paid) {
      ElMessage.success('支付成功')
      router.replace('/orders')
    } else {
      ElMessage.error('支付未完成，请重试')
    }
  } catch (e) {
    /* 已提示 */
  } finally {
    paying.value = false
  }
}

onMounted(() => {
  load()
  timer = setInterval(() => { now.value = Date.now() }, 1000)
})

onBeforeUnmount(() => clearInterval(timer))
</script>

<template>
  <div class="page">
    <div style="display:flex;align-items:center;gap:14px;margin-bottom:26px">
      <button class="btn-ghost" @click="router.back()">返回</button>
      <span class="dim">支付</span>
    </div>

    <PageState :loading="loading" :empty="!order" empty-text="订单不存在">
      <section class="panel pay-card">
        <p class="eyebrow">Payment</p>
        <h1 class="pay-title">{{ order.productTitle }}</h1>

        <div class="pay-amount"><small>¥</small>{{ Number(order.payAmount).toFixed(2) }}</div>
        <p class="dim" style="margin-top:8px">
          {{ order.orderNo }} · 数量 {{ order.quantity }}
        </p>

        <template v-if="order.status === 10">
          <p v-if="!expired" class="pay-clock">剩余支付时间 <b>{{ timeText }}</b></p>
          <p v-else class="pay-expired">已超时，库存和优惠券已退回</p>

          <button class="btn-gold" style="width:100%;margin-top:24px;padding:13px 22px"
                  :disabled="paying || expired" @click="pay">
            {{ expired ? '已超时' : paying ? '处理中…' : '确认支付（模拟）' }}
          </button>

          <p class="dim" style="margin-top:16px;line-height:1.9">
            mock 渠道：后端会签一条回调报文，走的是真实的回调处理链路（验签 → 幂等 → 状态分支）。
          </p>
        </template>

        <template v-else>
          <p class="pay-state">当前状态：{{ statusText[order.status] || order.status }}</p>
          <button class="btn-ghost" style="margin-top:22px" @click="router.replace('/orders')">
            去看订单
          </button>
        </template>
      </section>
    </PageState>
  </div>
</template>

<style scoped>
.pay-card {
  max-width: 460px;
  margin: 32px auto 0;
  padding: 38px 34px 34px;
  text-align: center;
}
.pay-title {
  font-size: 20px;
  margin: 14px 0 0;
  letter-spacing: .03em;
}
.pay-amount {
  margin-top: 22px;
  font-family: var(--font-serif);
  font-size: 52px;
  line-height: 1;
  color: var(--gold-4);
}
.pay-amount small { font-size: 24px; margin-right: 2px; opacity: .8; }

.pay-clock { margin-top: 26px; font-size: 13px; color: var(--text-2); letter-spacing: .08em; }
.pay-clock b { font-family: var(--font-serif); font-size: 20px; color: var(--gold-4); margin-left: 6px; }
.pay-expired { margin-top: 26px; font-size: 13px; color: var(--danger); }
.pay-state { margin-top: 26px; color: var(--text-2); font-size: 14px; }
</style>
