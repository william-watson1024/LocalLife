<script setup>
import { onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const route = useRoute()
const router = useRouter()
const merchant = ref(null)
const products = ref([])
const loading = ref(true)

onMounted(async () => {
  loading.value = true
  try {
    const id = route.params.id
    const [m, p] = await Promise.all([api.merchant(id), api.merchantProducts(id)])
    merchant.value = m
    products.value = p
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <div class="page">
    <el-page-header content="商家详情" @back="router.back()" style="margin-bottom:16px" />
    <PageState :loading="loading" :empty="!merchant">
      <el-card v-if="merchant" shadow="never" style="margin-bottom:16px">
        <div style="display:flex;justify-content:space-between;align-items:start;flex-wrap:wrap;gap:12px">
          <div>
            <div style="font-size:20px;font-weight:700">{{ merchant.name }}</div>
            <div class="muted" style="margin-top:8px">{{ merchant.category }} · 人均 ¥{{ merchant.avgPrice }}</div>
            <div class="muted" style="margin-top:4px">{{ merchant.address }}</div>
          </div>
          <el-tag type="warning" size="large">{{ merchant.rating }} 分</el-tag>
        </div>
        <div style="margin-top:12px;display:flex;gap:8px;flex-wrap:wrap">
          <el-tag v-if="merchant.hasPrivateRoom === 1" type="success">有包间</el-tag>
          <el-tag v-if="merchant.metroDistanceM">距地铁 {{ merchant.metroDistanceM }} 米</el-tag>
          <el-tag v-if="merchant.spicyLevel" type="danger">辣度 {{ merchant.spicyLevel }}/3</el-tag>
        </div>
      </el-card>

      <div class="page-title">套餐</div>
      <PageState :loading="false" :empty="!products.length" empty-text="该商家暂无套餐">
        <div class="grid">
          <el-card v-for="p in products" :key="p.id" shadow="hover">
            <div style="display:flex;justify-content:space-between;align-items:start">
              <div style="font-weight:600">{{ p.title }}</div>
              <el-tag size="small" :type="p.stock > 0 ? 'success' : 'info'">{{ p.stock > 0 ? '库存 ' + p.stock : '售罄' }}</el-tag>
            </div>
            <div class="muted" style="margin-top:8px;min-height:36px">{{ p.description }}</div>
            <div style="margin-top:12px;display:flex;align-items:baseline">
              <span class="price">¥{{ p.salePrice }}</span>
              <span class="strike">¥{{ p.originalPrice }}</span>
            </div>
          </el-card>
        </div>
      </PageState>
    </PageState>
  </div>
</template>