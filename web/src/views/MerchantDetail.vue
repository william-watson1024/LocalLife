<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api, cartApi, reviewApi } from '../api'
import { auth } from '../store/auth'
import { cart } from '../store/cart'
import FavoriteButton from '../components/FavoriteButton.vue'
import PageState from '../components/PageState.vue'
import { useFavoriteState } from '../composables/useFavorites'
import { fetchAllPages, usePagedList } from '../composables/usePagedList'

const route = useRoute()
const router = useRouter()
const merchantId = route.params.id
const merchant = ref(null)
const products = ref([])
const loading = ref(true)
const favorites = useFavoriteState('MERCHANT')

// 商家评分汇总 { average, count }：只有数量和平均分，评价正文走下面的分页列表。
// 加载失败只让头部的「—」出现，不挡住整页。
const summary = ref(null)
const reviewsFailed = ref(false)
// 每页 5 条：评价正文较长，一次铺太多反而不好读
const {
  list: reviews,
  hasMore: reviewsHasMore,
  loading: reviewsLoading,
  loadingMore: reviewsMoreLoading,
  load: loadReviews
} = usePagedList((page, size) => reviewApi.merchant(merchantId, { page, size }), 5)

// 新店没有真实评价/人均，后端会给 0；这里显示「暂无」而不是 0 分、¥0
const ratingText = (value) => (Number(value) > 0 ? value : '暂无评分')
const priceText = (value) => (Number(value) > 0 ? `¥${value}` : '暂无')
const merchantTags = computed(() => String(merchant.value?.tags || '')
  .split(/[,，、]/)
  .map((t) => t.trim())
  .filter(Boolean))

/** 星级：实心与空心用同样的字数，避免不同评分之间行内跳动 */
const starCount = (rating) => Math.max(0, Math.min(5, Number(rating) || 0))
const stars = (rating) => '★'.repeat(starCount(rating))
const hollowStars = (rating) => '☆'.repeat(5 - starCount(rating))
const fmtDate = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '')

function buy(p) {
  router.push('/checkout/' + p.id)
}

// 加购中的商品 id：只锁当前卡片，别的套餐还能继续加
const adding = ref({})

async function addToCart(p) {
  if (adding.value[p.id]) return
  if (!auth.token) {
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  adding.value = { ...adding.value, [p.id]: true }
  try {
    await cartApi.add({ productId: p.id, quantity: 1 })
    ElMessage.success('已加入购物车')
    cart.refresh()
  } catch {
    // 库存不足/未登录等已由 request 统一提示
  } finally {
    const next = { ...adding.value }
    delete next[p.id]
    adding.value = next
  }
}

async function loadSummary() {
  try {
    summary.value = await reviewApi.summary(merchantId)
  } catch {
    summary.value = null
  }
}

/** 列表加载失败由本地区块提示；加载更多失败保留已有列表，不把整块换成错误 */
async function loadReviewList(reset = true) {
  if (reset) reviewsFailed.value = false
  try {
    await loadReviews(reset)
  } catch {
    if (reset) reviewsFailed.value = true
  }
}

onMounted(async () => {
  try {
    // 店内套餐不做「加载更多」，但也不能只显示第一页——按 hasMore 取齐
    const [m, p] = await Promise.all([
      api.merchant(merchantId),
      fetchAllPages((page, size) => api.merchantProducts(merchantId, { page, size }))
    ])
    merchant.value = m
    products.value = p
    if (m?.id) favorites.loadStatus([m.id])
  } catch {
    // 商家不存在 / 网络异常：request 已经提示过，不再拿评价接口重复报错
    return
  } finally {
    loading.value = false
  }

  loadSummary()
  loadReviewList()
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
        <div class="hero-stats" style="margin-top:28px;flex-wrap:wrap;row-gap:18px">
          <div>
            <div class="stat-num gold-text" :class="{ 'stat-none': !(Number(merchant.rating) > 0) }">
              {{ ratingText(merchant.rating) }}
            </div>
            <div class="stat-label">评分</div>
          </div>
          <div>
            <div class="stat-num gold-text">{{ summary ? summary.count : '—' }}</div>
            <div class="stat-label">评价</div>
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
              <div v-if="p.stock > 0" style="display:flex;gap:10px;margin-top:16px">
                <button class="btn-ghost" style="flex:1;padding:9px 0;font-size:12px"
                        :disabled="!!adding[p.id]" @click="addToCart(p)">
                  {{ adding[p.id] ? '加入中…' : '加入购物车' }}
                </button>
                <button class="btn-gold" style="flex:1;padding:9px 0;font-size:12px" @click="buy(p)">
                  立即购买
                </button>
              </div>
              <button v-else class="btn-gold" style="width:100%;margin-top:16px;padding:9px 0;font-size:12px"
                      disabled>
                已售罄
              </button>
            </article>
          </div>
        </PageState>
      </div>

      <div class="section">
        <div class="review-title">
          <div>
            <p class="eyebrow">Reviews</p>
            <h2 style="font-size:24px;margin:10px 0 0">用户评价</h2>
          </div>
          <p v-if="summary && summary.count" class="dim" style="margin:0;letter-spacing:.06em">
            平均 <span class="gold-text">{{ summary.average }}</span> 分 · 共 {{ summary.count }} 条
          </p>
        </div>

        <p v-if="reviewsFailed" class="review-state is-error">评价加载失败，请稍后重试</p>
        <PageState v-else :loading="reviewsLoading" :empty="!reviews.length" empty-text="暂无评价">
          <ul class="review-list">
            <li v-for="r in reviews" :key="r.id" class="review-item">
              <div class="review-head">
                <span class="review-nick">{{ r.userNickname || '匿名用户' }}</span>
                <span class="review-stars">
                  <span class="stars-on">{{ stars(r.rating) }}</span>
                  <span class="stars-off">{{ hollowStars(r.rating) }}</span>
                </span>
                <span class="dim review-time">{{ fmtDate(r.createdAt) }}</span>
              </div>
              <p v-if="r.content" class="review-content">{{ r.content }}</p>
              <p v-else class="review-content is-empty">只打了星，没有写文字</p>
            </li>
          </ul>

          <div v-if="reviewsHasMore" style="text-align:center;margin-top:22px">
            <button class="btn-ghost" :disabled="reviewsMoreLoading" @click="loadReviewList(false)">
              {{ reviewsMoreLoading ? '加载中…' : '加载更多' }}
            </button>
          </div>
        </PageState>
      </div>
    </PageState>
  </div>
</template>

<style scoped>
/* 「暂无评分」比数字长，缩一档避免把三个指标挤出行 */
.stat-none { font-size: 18px; letter-spacing: .04em; }

.review-title {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 22px;
}
.review-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.review-item {
  padding: 18px 20px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: linear-gradient(180deg, var(--ink-3), var(--ink-2));
}
.review-head {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}
.review-nick {
  font-size: 13px;
  color: var(--text-1);
  letter-spacing: .04em;
}
.review-stars {
  font-size: 13px;
  line-height: 1;
  letter-spacing: .12em;
}
.review-stars .stars-on { color: var(--gold-4); }
.review-stars .stars-off { color: var(--line-2); }
.review-time { margin-left: auto; }
.review-content {
  margin: 10px 0 0;
  color: var(--text-2);
  font-size: 13px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
}
.review-content.is-empty { color: var(--text-3); }
.review-state {
  padding: 22px;
  border: 1px dashed var(--line-2);
  border-radius: var(--r-md);
  color: var(--text-3);
  font-size: 12.5px;
  letter-spacing: .06em;
  text-align: center;
}
.review-state.is-error { color: var(--danger); }
</style>
