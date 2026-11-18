<script setup>
import { onMounted, ref, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'
import { usePagedList, fetchAllPages } from '../composables/usePagedList'

const templates = ref([])
const initialLoading = ref(true)
const receiving = ref(null)
const tab = ref('available')
// 「哪些模板已经领过」必须看全部券，不能只看当前页：否则已用在后面页的券会重新显示「立即领取」
const ownedIds = ref(new Set())

const statusText = { 0: '未使用', 1: '已锁定', 2: '已使用', 3: '已过期' }

const statusFilter = computed(() => {
  if (tab.value === 'available') return '0'
  if (tab.value === 'used') return '2,3'
  return ''
})

const {
  list: mine, total: mineTotal, hasMore, loading, loadingMore, load: loadMine
} = usePagedList((page, size) => api.myCoupons({ status: statusFilter.value, page, size }), 10)

async function loadTemplates() {
  // 现在只有 10 张，但「一次拿完」要按 hasMore 取，不能赌以后不会超过一页
  templates.value = await fetchAllPages((page, size) => api.couponTemplates({ page, size }))
}

async function loadOwned() {
  const all = await fetchAllPages((page, size) => api.myCoupons({ page, size }))
  ownedIds.value = new Set(all.map((c) => c.templateId))
}

async function firstLoad() {
  initialLoading.value = true
  try {
    await Promise.all([loadTemplates(), loadOwned(), loadMine(true)])
  } finally {
    initialLoading.value = false
  }
}

function pickTab(value) {
  tab.value = value
  loadMine(true)
}

async function receive(t) {
  receiving.value = t.id
  try {
    await api.receiveCoupon(t.id)
    ElMessage.success('领取成功')
    // 发行量、我的券、已领标记三者都会变，一起刷新
    await Promise.all([loadTemplates(), loadOwned(), loadMine(true)])
  } catch (e) { /* 已提示 */ } finally { receiving.value = null }
}

const owned = (t) => ownedIds.value.has(t.id)
const remain = (t) => t.totalCount - t.issuedCount

onMounted(firstLoad)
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

    <PageState :loading="initialLoading" :empty="!templates.length && !mine.length" empty-text="暂无可领取的券">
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
          <h2 style="font-size:20px;margin:0">我的券 <span class="dim" style="font-size:13px">共 {{ mineTotal }} 张</span></h2>
          <div style="display:flex;gap:10px">
            <span class="chip" :class="{ 'chip-plain': tab !== 'available' }" style="cursor:pointer"
                  @click="pickTab('available')">可用</span>
            <span class="chip" :class="{ 'chip-plain': tab !== 'used' }" style="cursor:pointer"
                  @click="pickTab('used')">已用 / 过期</span>
            <span class="chip" :class="{ 'chip-plain': tab !== 'all' }" style="cursor:pointer"
                  @click="pickTab('all')">全部</span>
          </div>
        </div>

        <PageState :loading="loading" :empty="!mine.length" empty-text="这里还是空的">
          <div class="tickets">
            <div v-for="c in mine" :key="c.id" class="ticket" :class="{ owned: c.status !== 0 }">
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

          <div v-if="hasMore" style="text-align:center;margin-top:26px">
            <button class="btn-ghost" :disabled="loadingMore" @click="loadMine(false)">
              {{ loadingMore ? '加载中…' : '加载更多' }}
            </button>
          </div>
        </PageState>
      </div>
    </PageState>
  </div>
</template>
