<script setup>
import { onMounted, ref, computed } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const router = useRouter()
const list = ref([])
const loading = ref(true)
const keyword = ref('')
const category = ref('')

const categories = computed(() => [...new Set(list.value.map((m) => m.category))])

async function load() {
  loading.value = true
  try {
    list.value = await api.merchants({ keyword: keyword.value, category: category.value })
  } finally {
    loading.value = false
  }
}

function reset() {
  keyword.value = ''
  category.value = ''
  load()
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-title">商家</div>
    <div class="toolbar">
      <el-input v-model="keyword" placeholder="搜商家名称" clearable style="width:220px" @keyup.enter="load" @clear="load" />
      <el-select v-model="category" placeholder="全部品类" clearable style="width:150px" @change="load">
        <el-option v-for="c in categories" :key="c" :label="c" :value="c" />
      </el-select>
      <el-button type="primary" @click="load">搜索</el-button>
      <el-button @click="reset">重置</el-button>
      <span class="muted">共 {{ list.length }} 家</span>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有找到商家">
      <div class="grid">
        <el-card v-for="m in list" :key="m.id" shadow="hover" class="card-click" :body-style="{ padding: '0' }"
                 @click="router.push('/merchants/' + m.id)">
          <div class="cover" :style="{ background: 'linear-gradient(135deg,#7f9cf5,#5a67d8)' }">🍽</div>
          <div style="padding:16px">
            <div style="display:flex;justify-content:space-between;align-items:start">
              <div style="font-size:16px;font-weight:600">{{ m.name }}</div>
              <el-tag size="small" type="warning">{{ m.rating }} 分</el-tag>
            </div>
            <div class="muted" style="margin-top:8px">{{ m.category }} · 人均 ¥{{ m.avgPrice }}</div>
            <div class="muted" style="margin-top:4px">{{ m.address }}</div>
            <div style="margin-top:10px;display:flex;gap:6px;flex-wrap:wrap">
              <el-tag v-if="m.hasPrivateRoom === 1" size="small" type="success">有包间</el-tag>
              <el-tag v-if="m.metroDistanceM" size="small">地铁 {{ m.metroDistanceM }}m</el-tag>
              <el-tag v-if="m.spicyLevel" size="small" type="danger">辣度 {{ m.spicyLevel }}</el-tag>
            </div>
          </div>
        </el-card>
      </div>
    </PageState>
  </div>
</template>