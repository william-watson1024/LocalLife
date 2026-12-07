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
const priceText = (value) => (Number(value) > 0 ? `¥${value}` : '暂无')
// 评分要有评价支撑才算数：只有明确查到 0 条评价时才降级成「暂无评分」，
// summary 还没回来（null）或拉取失败时照常显示，避免先闪一下「暂无评分」
const ratingDisplay = computed(() => {
  if (!(Number(merchant.value?.rating) > 0)) return '暂无评分'
  if (summary.value && !(Number(summary.value.count) > 0)) return '暂无评分'
  return merchant.value.rating
})
const merchantTags = computed(() => {
  const tags = String(merchant.value?.tags || '')
    .split(/[,，、]/)
    .map((t) => t.trim())
    .filter(Boolean)
    // 「地铁」和地址行里的「距地铁 Nm」重复，不再单独贴一张
    .filter((t) => !/地铁/.test(t))
  // 标签里已经写了「包间」时不再重复显示独立的「有包间」贴纸
  return merchant.value?.hasPrivateRoom === 1
    ? tags.filter((t) => !/包间|包厢/.test(t))
    : tags
})
const hasTags = computed(() => merchantTags.value.length > 0
  || merchant.value?.hasPrivateRoom === 1
  || !!merchant.value?.spicyLevel)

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
  <div class="detail">
    <!-- 加载/空态放在 page 里，避免 panel 贴着视口边；正常态的黑块要通栏，所以单独分支 -->
    <div v-if="loading" class="page">
      <PageState loading />
    </div>
    <div v-else-if="!merchant" class="page">
      <PageState empty empty-text="商家不存在或已下架" />
    </div>

    <template v-else>
      <section class="hero detail-hero">
        <div class="hero-inner">
          <div class="d-top">
            <button class="btn-ghost d-back" @click="router.back()">← 返回</button>
            <span class="d-crumb">
              商家详情<span class="d-sep">/</span>{{ merchant.category || '本地商家' }}
            </span>
          </div>

          <div class="d-head">
            <div class="d-copy">
              <h1 class="d-name">{{ merchant.name }}</h1>
              <p class="d-addr">
                {{ merchant.address }}<template v-if="merchant.metroDistanceM"> · 距地铁 {{ merchant.metroDistanceM }}m</template>
              </p>
              <p class="d-contact">
                <span v-if="merchant.phone">电话 {{ merchant.phone }}</span>
                <span v-if="merchant.businessHours">营业时间 {{ merchant.businessHours }}</span>
              </p>
            </div>
            <FavoriteButton
              class="d-fav"
              label
              :active="favorites.isFavorite(merchant.id)"
              :busy="!!favorites.busy[merchant.id]"
              @toggle="favorites.toggle(merchant.id)"
            />
          </div>

          <div class="hero-stats d-stats">
            <div>
              <div class="stat-num stat-lime" :class="{ 'stat-none': ratingDisplay === '暂无评分' }">
                {{ ratingDisplay }}
              </div>
              <div class="stat-label">评分</div>
            </div>
            <div>
              <div class="stat-num stat-lime" :class="{ 'stat-none': !(Number(merchant.avgPrice) > 0) }">
                {{ priceText(merchant.avgPrice) }}
              </div>
              <div class="stat-label">人均</div>
            </div>
          </div>

          <div v-if="hasTags" class="d-tags">
            <span v-for="t in merchantTags" :key="t" class="chip chip-plain">{{ t }}</span>
            <span v-if="merchant.hasPrivateRoom === 1" class="chip">有包间</span>
            <span v-if="merchant.spicyLevel" class="chip chip-plain">辣度 {{ merchant.spicyLevel }}/3</span>
          </div>
        </div>
      </section>

      <div class="page detail-main">
        <section class="sec">
          <div class="sec-head">
            <h2 class="sec-title">在售套餐</h2>
            <span class="sec-meta">共 {{ products.length }} 个</span>
          </div>

          <PageState :loading="false" :empty="!products.length" empty-text="该商家暂无套餐">
            <div class="m-grid p-grid">
              <article v-for="p in products" :key="p.id" class="p-card">
                <div class="p-top">
                  <h3 class="p-title">{{ p.title }}</h3>
                  <span v-if="p.stock <= 0" class="chip chip-plain">售罄</span>
                  <span v-else-if="p.stock <= 20" class="chip">仅剩 {{ p.stock }} 份</span>
                </div>
                <p class="p-desc">{{ p.description }}</p>
                <div class="p-foot">
                  <div class="p-price-line">
                    <span class="p-price"><small>¥</small>{{ p.salePrice }}</span>
                    <span class="p-origin">¥{{ p.originalPrice }}</span>
                  </div>
                  <span class="p-sold">已售 {{ p.soldCount }}</span>
                </div>
                <div v-if="p.stock > 0" class="p-actions">
                  <button class="btn-ghost" :disabled="!!adding[p.id]" @click="addToCart(p)">
                    {{ adding[p.id] ? '加购中…' : '加购' }}
                  </button>
                  <button class="btn-primary" :disabled="!!adding[p.id]" @click="buy(p)">
                    购买
                  </button>
                </div>
                <button v-else class="btn-primary p-soldout" disabled>已售罄</button>
              </article>
            </div>
          </PageState>
        </section>

        <section class="sec">
          <div class="sec-head">
            <h2 class="sec-title">用户评价</h2>
            <p v-if="summary && summary.count" class="sec-meta">
              共 {{ summary.count }} 条 · 平均 <span class="score">{{ summary.average }}</span> 分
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
                  <span class="review-time">{{ fmtDate(r.createdAt) }}</span>
                </div>
                <p v-if="r.content" class="review-content">{{ r.content }}</p>
                <p v-else class="review-content is-empty">只打了星，没有写文字</p>
              </li>
            </ul>

            <div v-if="reviewsHasMore" class="load-more">
              <button class="btn-ghost" :disabled="reviewsMoreLoading" @click="loadReviewList(false)">
                {{ reviewsMoreLoading ? '加载中…' : '加载更多' }}
              </button>
            </div>
          </PageState>
        </section>
      </div>
    </template>
  </div>
</template>

<style scoped>
.hero-inner {
  max-width: 1180px;
  margin: 0 auto;
  padding: 0 24px;
}

/* ---------- 详情页黑块 ---------- */
.d-top {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 16px;
}
.d-back {
  padding: 8px 16px;
  border-color: rgba(255, 255, 255, .82);
  color: #fff;
  background: transparent;
  font-size: 14px;
}
.d-back:hover {
  border-color: var(--lime);
  background: var(--lime);
  color: var(--ink);
}
.d-crumb {
  font-size: 13px;
  letter-spacing: .06em;
  color: rgba(255, 255, 255, .56);
}
.d-sep { margin: 0 8px; color: rgba(255, 255, 255, .34); }

.d-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
  margin-top: 36px;
}
.d-copy { min-width: 0; }
.d-name {
  margin: 0;
  font-family: var(--font-display);
  font-size: clamp(32px, 4.4vw, 60px);
  font-weight: 700;
  line-height: 1.12;
  letter-spacing: 0;
  color: #fff;
  overflow-wrap: anywhere;
}
.d-addr {
  margin: 16px 0 0;
  max-width: 680px;
  font-size: 15px;
  line-height: 1.7;
  color: rgba(255, 255, 255, .72);
}
.d-contact {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 24px;
  margin: 8px 0 0;
  font-size: 14px;
  color: rgba(255, 255, 255, .56);
  font-variant-numeric: tabular-nums;
}

/* 收藏按钮沿用旧组件，这里只在黑块内改成白描边方块 */
.d-fav { flex: 0 0 auto; margin-bottom: 8px; }
.detail-hero :deep(.fav-btn),
.detail-hero :deep(.fav-btn.has-label) {
  height: auto;
  padding: 10px 18px;
  border: 2px solid rgba(255, 255, 255, .82);
  border-radius: 0;
  background: transparent;
  color: #fff;
  font-size: 14px;
  backdrop-filter: none;
}
.detail-hero :deep(.fav-btn:hover) {
  border-color: var(--lime);
  background: var(--lime);
  color: var(--ink);
  transform: none;
}
.detail-hero :deep(.fav-btn.is-active) {
  border-color: var(--lime);
  background: var(--lime);
  color: var(--ink);
}
.detail-hero :deep(.fav-btn.is-active .fav-heart) {
  color: var(--ink);
  text-shadow: none;
}

/* 只留评分和人均两项：共享 .hero-stats 是 4 栏，这里收到 2 栏，否则右边会空出两格 */
.d-stats {
  margin-top: 36px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
/* 绿只留给「评分」「人均」两个重点，评价数和距离退回白字，靠白色分隔线成组 */
.d-stats .stat-num {
  background: transparent;
  color: #fff;
}
.d-stats .stat-lime {
  background: var(--lime);
  color: var(--ink);
}
.d-stats .stat-none {
  font-size: 18px;
  letter-spacing: .02em;
}
.d-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 24px;
}
.d-tags .chip { font-size: 13px; }
.d-tags .chip-plain {
  color: #fff;
  border-color: rgba(255, 255, 255, .45);
  background: transparent;
}

/* ---------- 白底内容 ---------- */
.detail-main { padding-top: 56px; }
.sec { margin-top: 64px; }
.sec:first-child { margin-top: 0; }
.sec-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 24px;
  padding-bottom: 16px;
  border-bottom: 2px solid var(--ink);
}
.sec-title {
  margin: 0;
  font-size: 30px;
  line-height: 1.2;
}
.sec-meta {
  margin: 0;
  font-size: 14px;
  color: var(--ink-mute);
  letter-spacing: .04em;
  font-variant-numeric: tabular-nums;
}
.score {
  display: inline-block;
  padding: 0 6px;
  background: var(--lime);
  color: var(--ink);
  font-weight: 800;
}

/* ---------- 套餐卡 ---------- */
/* 套餐卡保持整行等高，描述在剩余空间里垂直居中，价格行不会吊在卡片中段 */
.p-grid { align-items: stretch; }
.p-card {
  box-shadow: var(--sh-hard);
  min-height: 0;
  padding: 20px;
}
.p-desc {
  display: flex;
  flex: 1;
  align-items: center;
  margin-top: 8px;
}
/* 价格继承正文 1.75 行高时，26px 数字会撑出 46px 的行盒，是「价格行留白」的主因 */
.p-price { line-height: 1.1; }
.p-foot { margin-top: 16px; }
.p-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}
.p-top .chip {
  flex: 0 0 auto;
  margin-top: 2px;
  padding: 4px 12px;
  font-size: 12px;
}
.p-price-line {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.p-sold {
  font-size: 13px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.p-actions {
  display: flex;
  gap: 12px;
  margin-top: 16px;
}
.p-actions .btn-ghost,
.p-actions .btn-primary {
  flex: 1;
  padding: 10px 8px;
  font-size: 14px;
}
.p-soldout {
  width: 100%;
  margin-top: 16px;
  padding: 10px 8px;
  font-size: 14px;
}

/* ---------- 评价：细线分隔的编辑式列表 ---------- */
.review-list {
  margin: 0;
  padding: 0;
  list-style: none;
  border-top: 2px solid var(--ink);
}
.review-item {
  padding: 20px 0;
  border-bottom: 1px solid var(--line);
}
.review-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}
.review-nick {
  font-size: 15px;
  font-weight: 700;
  color: var(--ink);
}
.review-stars {
  font-size: 14px;
  line-height: 1;
  letter-spacing: .1em;
}
.review-stars .stars-on { color: var(--ink); }
.review-stars .stars-off { color: var(--line-2); }
.review-time {
  margin-left: auto;
  font-size: 13px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.review-content {
  margin: 8px 0 0;
  font-size: 15px;
  line-height: 1.8;
  color: var(--ink-soft);
  white-space: pre-wrap;
  word-break: break-word;
}
.review-content.is-empty { color: var(--ink-mute); }
.review-state {
  padding: 22px;
  border: 1.5px solid var(--line);
  color: var(--ink-mute);
  font-size: 14px;
  letter-spacing: .04em;
  text-align: center;
}
.review-state.is-error { color: var(--danger); }
.load-more {
  margin-top: 28px;
  text-align: center;
}

/* PageState 的空态菱形还带旧的金色填充和柔光，共享组件不归本页改，这里先在本页收成黑描边 + 荧光绿块 */
:deep(.empty-mark) {
  border: 2px solid var(--ink);
  background: var(--lime);
  box-shadow: none;
  opacity: 1;
}
:deep(.empty-text) {
  font-size: 14px;
  letter-spacing: .08em;
  color: var(--ink-mute);
}

@media (max-width: 900px) {
  .d-head {
    flex-direction: column;
    align-items: flex-start;
    gap: 20px;
    margin-top: 28px;
  }
  .d-fav { margin-bottom: 0; }
  .d-stats { margin-top: 28px; }
  .detail-main { padding-top: 40px; }
  .sec { margin-top: 48px; }
  .sec-title { font-size: 26px; }
  .sec-head { flex-wrap: wrap; gap: 8px 16px; }
}

@media (max-width: 640px) {
  .d-name { font-size: 30px; }
  .d-contact { gap: 4px 16px; }
  .sec-title { font-size: 24px; }
  .review-time {
    width: 100%;
    margin-left: 0;
  }
  .p-actions .btn-ghost,
  .p-actions .btn-primary { font-size: 13px; }
}
</style>
