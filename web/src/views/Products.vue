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

function buy(p) {
  router.push('/checkout/' + p.id)
}

onMounted(load)
</script>

<template>
  <div class="page">
    <section style="padding:40px 0 30px">
      <p class="eyebrow">Packages</p>
      <h1 class="hero-title" style="font-size:clamp(30px,4vw,46px);margin-top:14px">
        精选<span class="gold-text">套餐</span>
      </h1>
      <p class="hero-sub">明码标价，库存实时。所见即所得。</p>
    </section>

    <div style="display:flex;gap:12px;flex-wrap:wrap;align-items:center;margin-bottom:26px">
      <el-input v-model="keyword" placeholder="搜套餐" clearable style="max-width:280px" size="large"
                @keyup.enter="load" @clear="load" />
      <el-select v-model="sort" size="large" style="width:170px">
        <el-option label="价格 · 由低到高" value="price-asc" />
        <el-option label="价格 · 由高到低" value="price-desc" />
        <el-option label="库存 · 优先" value="stock" />
      </el-select>
      <button class="btn-ghost" @click="load">刷新</button>
      <span class="dim" style="margin-left:auto">共 {{ list.length }} 个套餐</span>
    </div>

    <PageState :loading="loading" :empty="!sorted.length" empty-text="没有找到套餐">
      <div class="m-grid">
        <article v-for="p in sorted" :key="p.id" class="p-card" style="cursor:pointer"
                 @click="router.push('/merchants/' + p.merchantId)">
          <div style="display:flex;justify-content:space-between;gap:12px;align-items:flex-start">
            <h3 class="p-title">{{ p.title }}</h3>
            <span class="chip" :class="{ 'chip-plain': p.stock <= 0 }">{{ p.stock > 0 ? '有货' : '售罄' }}</span>
          </div>
          <p class="p-desc">{{ p.description }}</p>
          <div class="p-foot">
            <div>
              <span class="p-price"><small>¥</small>{{ p.salePrice }}</span>
              <span class="p-origin">¥{{ p.originalPrice }}</span>
            </div>
            <span class="dim">已售 {{ p.soldCount }}</span>
          </div>
          <button class="btn-gold" style="width:100%;margin-top:16px;padding:9px 0;font-size:12px"
                  :disabled="p.stock <= 0" @click.stop="buy(p)">
            {{ p.stock > 0 ? '立即购买' : '已售罄' }}
          </button>
        </article>
      </div>
    </PageState>
  </div>
</template>