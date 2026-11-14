<script setup>
import { onMounted, ref, computed } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const router = useRouter()
const list = ref([])
const loading = ref(true)
const keyword = ref('')
const sort = ref('price-asc')

const sorted = computed(() => {
  const arr = [...list.value]
  if (sort.value === 'price-asc') arr.sort((a, b) => a.salePrice - b.salePrice)
  if (sort.value === 'price-desc') arr.sort((a, b) => b.salePrice - a.salePrice)
  if (sort.value === 'stock') arr.sort((a, b) => b.stock - a.stock)
  return arr
})

async function load() {
  loading.value = true
  try {
    list.value = await api.products({ keyword: keyword.value })
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-title">套餐</div>
    <div class="toolbar">
      <el-input v-model="keyword" placeholder="搜套餐名称" clearable style="width:240px" @keyup.enter="load" @clear="load" />
      <el-button type="primary" @click="load">搜索</el-button>
      <el-select v-model="sort" style="width:150px">
        <el-option label="价格从低到高" value="price-asc" />
        <el-option label="价格从高到低" value="price-desc" />
        <el-option label="库存从多到少" value="stock" />
      </el-select>
      <span class="muted">共 {{ list.length }} 个</span>
    </div>

    <PageState :loading="loading" :empty="!sorted.length" empty-text="没有找到套餐">
      <div class="grid">
        <el-card v-for="p in sorted" :key="p.id" shadow="hover" class="card-click"
                 @click="router.push('/merchants/' + p.merchantId)">
          <div style="display:flex;justify-content:space-between;align-items:start">
            <div style="font-weight:600">{{ p.title }}</div>
            <el-tag size="small" :type="p.stock > 0 ? 'success' : 'info'">{{ p.stock > 0 ? '有货' : '售罄' }}</el-tag>
          </div>
          <div class="muted" style="margin-top:8px;min-height:36px">{{ p.description }}</div>
          <div style="margin-top:12px;display:flex;align-items:baseline;justify-content:space-between">
            <div>
              <span class="price">¥{{ p.salePrice }}</span>
              <span class="strike">¥{{ p.originalPrice }}</span>
            </div>
            <span class="muted">已售 {{ p.soldCount }}</span>
          </div>
        </el-card>
      </div>
    </PageState>
  </div>
</template>