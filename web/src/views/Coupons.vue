<script setup>
import { onMounted, ref, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const templates = ref([])
const mine = ref([])
const loading = ref(true)
const receiving = ref(null)
const tab = ref('available')

const statusText = { 0: '未使用', 1: '已锁定', 2: '已使用', 3: '已过期' }

const filtered = computed(() => {
  if (tab.value === 'available') return mine.value.filter((c) => c.status === 0)
  if (tab.value === 'used') return mine.value.filter((c) => c.status === 2 || c.status === 3)
  return mine.value
})

async function load() {
  loading.value = true
  try {
    const [t, m] = await Promise.all([api.couponTemplates(), api.myCoupons()])
    templates.value = t
    mine.value = m
  } finally {
    loading.value = false
  }
}

async function receive(t) {
  receiving.value = t.id
  try {
    await api.receiveCoupon(t.id)
    ElMessage.success('领取成功')
    await load()
  } catch (e) { /* 已提示 */ } finally { receiving.value = null }
}

const owned = (t) => mine.value.some((c) => c.templateId === t.id)
const remain = (t) => t.totalCount - t.issuedCount

onMounted(load)
</script>

<template>
  <div class="page">
    <section style="padding:40px 0 30px">
      <p class="eyebrow">Privileges</p>
      <h1 class="hero-title" style="font-size:clamp(30px,4vw,46px);margin-top:14px">
        会员<span class="gold-text">礼遇</span>
      </h1>
      <p class="hero-sub">领券即享，结算自动抵扣。</p>
    </section>

    <PageState :loading="loading" :empty="!templates.length && !mine.length" empty-text="暂无可领取的券">
      <div class="section" style="margin-top:0">
        <h2 style="font-size:20px;margin:0 0 18px">可领取</h2>
        <div class="tickets">
          <div v-for="t in templates" :key="t.id" class="ticket"
               :class="{ owned: owned(t), 'sold-out': remain(t) <= 0 }">
            <div class="ticket-left">
              <div class="ticket-amount"><small>¥</small>{{ t.discountAmount }}</div>
              <div class="ticket-cond">满 {{ t.thresholdAmount }} 可用</div>
            </div>
            <span class="ticket-notch"></span>
            <span class="ticket-notch b"></span>
            <div class="ticket-right">
              <div>
                <div class="ticket-title">{{ t.title }}</div>
                <div class="ticket-meta">
                  有效期 {{ t.validDays }} 天 · 剩余 {{ remain(t) }} 张
                </div>
              </div>
              <button class="btn-gold" style="align-self:flex-start;padding:7px 18px;font-size:12px"
                      :disabled="owned(t) || remain(t) <= 0 || receiving === t.id"
                      @click="receive(t)">
                {{ owned(t) ? '已领取' : remain(t) <= 0 ? '已领完' : receiving === t.id ? '领取中…' : '立即领取' }}
              </button>
            </div>
          </div>
        </div>
      </div>

      <div class="section">
        <div style="display:flex;align-items:baseline;justify-content:space-between;margin-bottom:18px">
          <h2 style="font-size:20px;margin:0">我的券</h2>
          <div style="display:flex;gap:10px">
            <span class="chip" :class="{ 'chip-plain': tab !== 'available' }" style="cursor:pointer"
                  @click="tab = 'available'">可用</span>
            <span class="chip" :class="{ 'chip-plain': tab !== 'used' }" style="cursor:pointer"
                  @click="tab = 'used'">已用 / 过期</span>
            <span class="chip" :class="{ 'chip-plain': tab !== 'all' }" style="cursor:pointer"
                  @click="tab = 'all'">全部</span>
          </div>
        </div>

        <PageState :loading="false" :empty="!filtered.length" empty-text="这里还是空的">
          <div class="tickets">
            <div v-for="c in filtered" :key="c.id" class="ticket" :class="{ owned: c.status !== 0 }">
              <div class="ticket-left">
                <div class="ticket-amount"><small>¥</small>{{ c.discountAmount }}</div>
                <div class="ticket-cond">满 {{ c.thresholdAmount }} 可用</div>
              </div>
              <span class="ticket-notch"></span>
              <span class="ticket-notch b"></span>
              <div class="ticket-right">
                <div>
                  <div class="ticket-title">{{ statusText[c.status] }}</div>
                  <div class="ticket-meta">
                    有效期至 {{ String(c.expireAt).replace('T', ' ').slice(0, 16) }}
                  </div>
                </div>
              </div>
            </div>
          </div>
        </PageState>
      </div>
    </PageState>
  </div>
</template>