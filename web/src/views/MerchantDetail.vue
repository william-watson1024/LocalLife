<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import FavoriteButton from '../components/FavoriteButton.vue'
import PageState from '../components/PageState.vue'
import { useFavoriteState } from '../composables/useFavorites'
import { fetchAllPages } from '../composables/usePagedList'

const route = useRoute()
const router = useRouter()
const merchant = ref(null)
const products = ref([])
const loading = ref(true)
const favorites = useFavoriteState('MERCHANT')

// 新店没有真实评价/人均，后端会给 0；这里显示「暂无」而不是 0 分、¥0
const ratingText = (value) => (Number(value) > 0 ? value : '暂无评分')
const priceText = (value) => (Number(value) > 0 ? `¥${value}` : '暂无')
const merchantTags = computed(() => String(merchant.value?.tags || '')
  .split(/[,，、]/)
  .map((t) => t.trim())
  .filter(Boolean))

function buy(p) {
  router.push('/checkout/' + p.id)
}

onMounted(async () => {
  try {
    const id = route.params.id
    // 店内套餐不做「加载更多」，但也不能只显示第一页——按 hasMore 取齐
    const [m, p] = await Promise.all([
      api.merchant(id),
      fetchAllPages((page, size) => api.merchantProducts(id, { page, size }))
    ])
    merchant.value = m
    products.value = p
    if (m?.id) favorites.loadStatus([m.id])
  } finally {
    loading.value = false
  }
})
</script>

<template>
  <div class="page">
    <div style="display:flex;align-items:center;gap:14px;margin-bottom:26px">
      <button class="btn-ghost" @click="router.back()">返回</button>
      <span class="dim">商家详情</span>
    </div>

    <PageState :loading="loading" :empty="!merchant">
      <section v-if="merchant" class="panel" style="padding:34px;position:relative;overflow:hidden">
        <div style="position:absolute;right:-80px;top:-120px;width:360px;height:360px;
                    background:radial-gradient(closest-side,rgba(201,162,39,.14),transparent 70%)"></div>
        <p class="eyebrow">{{ merchant.category }}</p>
        <div style="display:flex;align-items:center;gap:16px;flex-wrap:wrap">
          <h1 style="font-size:34px;margin:12px 0 0">{{ merchant.name }}</h1>
          <FavoriteButton
            style="margin-top:10px"
            label
            :active="favorites.isFavorite(merchant.id)"
            :busy="!!favorites.busy[merchant.id]"
            @toggle="favorites.toggle(merchant.id)"
          />
        </div>
        <p class="muted" style="margin-top:12px">{{ merchant.address }}</p>
        <p v-if="merchant.phone" class="muted" style="margin-top:8px">电话 {{ merchant.phone }}</p>
        <p v-if="merchant.businessHours" class="muted" style="margin-top:6px">
          营业时间 {{ merchant.businessHours }}
        </p>
        <div class="hero-stats" style="margin-top:28px">
          <div>
            <div class="stat-num gold-text" :class="{ 'stat-none': !(Number(merchant.rating) > 0) }">
              {{ ratingText(merchant.rating) }}
            </div>
            <div class="stat-label">评分</div>
          </div>
          <div>
            <div class="stat-num gold-text" :class="{ 'stat-none': !(Number(merchant.avgPrice) > 0) }">
              {{ priceText(merchant.avgPrice) }}
            </div>
            <div class="stat-label">人均</div>
          </div>
          <div v-if="merchant.metroDistanceM">
            <div class="stat-num gold-text">{{ merchant.metroDistanceM }}m</div>
            <div class="stat-label">距地铁</div>
          </div>
        </div>
        <div style="display:flex;gap:8px;margin-top:26px;flex-wrap:wrap">
          <span v-for="t in merchantTags" :key="t" class="chip chip-plain">{{ t }}</span>
          <span v-if="merchant.hasPrivateRoom === 1" class="chip">有包间</span>
          <span v-if="merchant.spicyLevel" class="chip chip-plain">辣度 {{ merchant.spicyLevel }}/3</span>
        </div>
      </section>

      <div class="section">
        <p class="eyebrow">Packages</p>
        <h2 style="font-size:24px;margin:10px 0 22px">在售套餐</h2>

        <PageState :loading="false" :empty="!products.length" empty-text="该商家暂无套餐">
          <div class="m-grid">
            <article v-for="p in products" :key="p.id" class="p-card">
              <div style="display:flex;justify-content:space-between;gap:12px;align-items:flex-start">
                <h3 class="p-title">{{ p.title }}</h3>
                <span class="chip" :class="{ 'chip-plain': p.stock <= 0 }">
                  {{ p.stock > 0 ? '余 ' + p.stock : '售罄' }}
                </span>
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
                      :disabled="p.stock <= 0" @click="buy(p)">
                {{ p.stock > 0 ? '立即购买' : '已售罄' }}
              </button>
            </article>
          </div>
        </PageState>
      </div>
    </PageState>
  </div>
</template>

<style scoped>
/* 「暂无评分」比数字长，缩一档避免把三个指标挤出行 */
.stat-none { font-size: 18px; letter-spacing: .04em; }
</style>