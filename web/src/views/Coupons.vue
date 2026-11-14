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
const statusType = { 0: 'success', 1: 'warning', 2: 'info', 3: 'info' }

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
  } catch (e) {
    // 已提示
  } finally {
    receiving.value = null
  }
}

function owned(t) {
  return mine.value.some((c) => c.templateId === t.id)
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-title">优惠券</div>

    <el-card shadow="never" style="margin-bottom:20px">
      <template #header><span style="font-weight:600">可领取</span></template>
      <PageState :loading="loading" :empty="!templates.length" empty-text="暂无可领取的券">
        <div class="grid">
          <div v-for="t in templates" :key="t.id"
               style="border:1px dashed #dcdfe6;border-radius:8px;padding:16px;display:flex;justify-content:space-between;align-items:center;gap:12px">
            <div>
              <div style="font-weight:600">{{ t.title }}</div>
              <div class="muted" style="margin-top:6px">满 ¥{{ t.thresholdAmount }} 可用 · 有效期 {{ t.validDays }} 天</div>
              <div class="muted" style="margin-top:4px">剩余 {{ t.totalCount - t.issuedCount }} / {{ t.totalCount }}</div>
            </div>
            <div style="text-align:right">
              <div class="price">¥{{ t.discountAmount }}</div>
              <el-button type="primary" size="small" style="margin-top:8px"
                         :disabled="owned(t) || t.totalCount - t.issuedCount <= 0"
                         :loading="receiving === t.id" @click="receive(t)">
                {{ owned(t) ? '已领取' : '领取' }}
              </el-button>
            </div>
          </div>
        </div>
      </PageState>
    </el-card>

    <el-card shadow="never">
      <template #header><span style="font-weight:600">我的券</span></template>
      <el-tabs v-model="tab">
        <el-tab-pane label="可用" name="available" />
        <el-tab-pane label="已用/过期" name="used" />
        <el-tab-pane label="全部" name="all" />
      </el-tabs>
      <PageState :loading="loading" :empty="!filtered.length" empty-text="还没有券">
        <div class="grid">
          <div v-for="c in filtered" :key="c.id" style="border:1px solid #ebeef5;border-radius:8px;padding:16px">
            <div style="display:flex;justify-content:space-between;align-items:center">
              <span class="price">¥{{ c.discountAmount }}</span>
              <el-tag size="small" :type="statusType[c.status]">{{ statusText[c.status] }}</el-tag>
            </div>
            <div class="muted" style="margin-top:8px">满 ¥{{ c.thresholdAmount }} 可用</div>
            <div class="muted" style="margin-top:4px">有效期至 {{ String(c.expireAt).replace('T', ' ').slice(0, 16) }}</div>
          </div>
        </div>
      </PageState>
    </el-card>
  </div>
</template>