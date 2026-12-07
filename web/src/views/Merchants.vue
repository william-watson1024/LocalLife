<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api'
import FavoriteButton from '../components/FavoriteButton.vue'
import PageState from '../components/PageState.vue'
import { useFavoriteState } from '../composables/useFavorites'
import { usePagedList } from '../composables/usePagedList'

const router = useRouter()
const keyword = ref('')
// 已提交的搜索词：输入框改了但没点搜索时，翻页仍按上一次的条件查
const appliedKeyword = ref('')
const category = ref('')
const categories = ref([])

// 首屏多一屏：12 家，正好铺满三行
const { list, total, hasMore, loading, loadingMore, load } = usePagedList(
  (page, size) => api.merchants({ keyword: appliedKeyword.value, category: category.value, page, size }),
  12
)

// 心形状态按当前页批量拉取；列表换页/换筛选时 watch 会重新拉，旧响应由 composable 自己丢弃
const favorites = useFavoriteState('MERCHANT')
watch(list, (rows) => favorites.loadStatus(rows.map((m) => m.id)), { immediate: true })

// 平台运营位：首页横幅 + 一条公告。属于锦上添花，接口失败时静默跳过，不能影响商家列表。
const banners = ref([])
const bannerIndex = ref(0)
const bannerImgError = ref(false)
const announcement = ref(null)
const announcementVisible = ref(false)
const activeBanner = computed(() => banners.value[bannerIndex.value] || null)
const hasBannerImage = computed(() => !!(activeBanner.value?.imageUrl && !bannerImgError.value))

watch(bannerIndex, () => { bannerImgError.value = false })

// linkUrl 可能是站内路径或外链：外链新窗口打开，站内用路由跳转
function openLink(url) {
  if (!url) return
  if (/^https?:\/\//i.test(url)) window.open(url, '_blank', 'noopener')
  else router.push(url)
}

async function loadPromotions() {
  const [activityRes, announcementRes] = await Promise.allSettled([
    api.activities({ type: 'BANNER' }, { silent: true }),
    api.announcements({ limit: 1 }, { silent: true })
  ])
  if (activityRes.status === 'fulfilled' && Array.isArray(activityRes.value)) {
    banners.value = activityRes.value.filter((item) => item && item.title)
  }
  if (announcementRes.status === 'fulfilled' && Array.isArray(announcementRes.value)) {
    announcement.value = announcementRes.value[0] || null
  }
}

const fmtNoticeTime = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '')

// 封面不再用深色渐变 + emoji：黑 / 荧光绿 / 浅灰三种色块 + 品类汉字。
// 颜色按品类固定，同品类永远同色（不能按 id 轮换，否则颜色看起来像有含义）；
// 新品类没有配置时用名称哈希取色，同样与 id、排序无关。
const CATEGORY_TONE = {
  '火锅': 'ink',
  '烧烤': 'ink',
  '西餐': 'ink',
  '咖啡': 'lime',
  '亲子': 'lime',
  '甜品': 'lime',
  '日料': 'paper',
  '江浙菜': 'paper'
}
const TONES = ['ink', 'lime', 'paper']
const coverWord = (m) => m.category || '美食'
function toneOf(m) {
  const word = coverWord(m)
  if (CATEGORY_TONE[word]) return CATEGORY_TONE[word]
  let sum = 0
  for (const ch of word) sum += ch.codePointAt(0)
  return TONES[sum % TONES.length]
}

function search() {
  // 只有「明确的筛选动作」才把输入框同步成查询条件，翻页永远复用 appliedKeyword
  appliedKeyword.value = keyword.value.trim()
  load(true)
}

function pickCategory(c) {
  // 点分类也算一次筛选：输入框里已经写了的词一并生效，结果才和看到的一致
  appliedKeyword.value = keyword.value.trim()
  category.value = category.value === c ? '' : c
  load(true)
}

onMounted(() => {
  load(true)
  loadPromotions()
  // 分类必须来自全库：从当前页算的话，第二页就会少几个分类
  api.merchantCategories().then((c) => { categories.value = c }).catch(() => {})
})
</script>

<template>
  <div class="home">
    <!-- 通栏黑块：和顶部黑板无缝接成一块，内容仍收在 1180 -->
    <section class="hero">
      <div class="hero-inner">
        <span class="eyebrow">本周甄选 · {{ total || '—' }} 家</span>
        <h1 class="hero-title">
          城中甄选，<br />
          <span class="hero-outline">一席一店皆有名堂</span>
        </h1>
        <p class="hero-sub">
          从火锅到江浙菜，从手冲咖啡到炭火烧烤。每一家都经过品控，每一单都可追溯。
        </p>

        <div class="hero-search">
          <el-input v-model="keyword" size="large" placeholder="搜店名、品类、街区" clearable
                    @keyup.enter="search" @clear="search" />
          <button class="btn-primary" @click="search">搜索</button>
        </div>

        <!-- 商家入口：商户端是独立登录态，首页给一个直达工作台（未登录时先显示商户登录）。 -->
        <div class="hero-entries">
          <button type="button" class="btn-ghost hero-ghost" @click="router.push('/merchant/verify')">
            商家端登录
          </button>
          <span class="hero-entry-hint">已入驻商家从这里进入工作台</span>
        </div>
      </div>
    </section>

    <div class="page home-main">
      <!-- 数据带：黑块下方的白底横带，数字用荧光绿标出，底边压一道黑线 -->
      <div class="stats-strip">
        <div>
          <div class="stat-num">{{ total }}</div>
          <div class="stat-label">在营商家</div>
        </div>
        <div>
          <div class="stat-num">24h</div>
          <div class="stat-label">营业时长</div>
        </div>
        <div>
          <div class="stat-num">4.6</div>
          <div class="stat-label">平均评分</div>
        </div>
      </div>

      <div v-if="announcement" class="notice-bar panel">
        <span class="notice-tag">公告</span>
        <button type="button" class="notice-title" @click="announcementVisible = true">
          {{ announcement.title }}
        </button>
        <span class="notice-more">查看</span>
      </div>

      <div v-if="activeBanner" class="promo-banner"
           :class="{ clickable: !!activeBanner.linkUrl, 'has-media': hasBannerImage }"
           @click="openLink(activeBanner.linkUrl)">
        <div class="promo-copy">
          <span class="promo-tag">平台活动</span>
          <h2 class="promo-title">{{ activeBanner.title }}</h2>
          <p v-if="activeBanner.subtitle" class="promo-sub">{{ activeBanner.subtitle }}</p>
          <div class="promo-foot">
            <span v-if="activeBanner.linkUrl" class="promo-cta">了解详情 →</span>
            <div v-if="banners.length > 1" class="promo-dots" @click.stop>
              <button v-for="(b, i) in banners" :key="b.id ?? i" type="button"
                      class="promo-dot" :class="{ on: i === bannerIndex }"
                      :aria-label="'查看第 ' + (i + 1) + ' 个活动'"
                      @click="bannerIndex = i" />
            </div>
          </div>
        </div>
        <div v-if="hasBannerImage" class="promo-media">
          <img class="promo-img" :src="activeBanner.imageUrl" :alt="activeBanner.title"
               @error="bannerImgError = true" />
        </div>
      </div>

      <div class="list-head">
        <h2 class="list-title">门店精选</h2>
        <span class="list-count">共 {{ loading ? '—' : total }} 家</span>
      </div>

      <div class="toolbar">
        <button type="button" class="chip" :class="{ 'chip-plain': category }"
                @click="pickCategory('')">全部</button>
        <button v-for="c in categories" :key="c" type="button" class="chip"
                :class="{ 'chip-plain': category !== c }"
                @click="pickCategory(c)">{{ c }}</button>
      </div>

      <PageState :loading="loading" :empty="!list.length" empty-text="没有找到符合条件的商家">
        <div class="m-grid">
          <article v-for="m in list" :key="m.id" class="m-card" @click="router.push('/merchants/' + m.id)">
            <div class="m-cover" :class="'tone-' + toneOf(m)">
              <FavoriteButton
                class="m-fav"
                :active="favorites.isFavorite(m.id)"
                :busy="!!favorites.busy[m.id]"
                @toggle="favorites.toggle(m.id)"
              />
              <span class="m-glyph">{{ coverWord(m) }}</span>
              <span class="m-rating">{{ Number(m.rating) > 0 ? m.rating : '暂无评分' }}</span>
            </div>
            <div class="m-body">
              <h3 class="m-name">{{ m.name }}</h3>
              <p class="m-meta">
                {{ m.category }}
                <template v-if="m.metroDistanceM"> · 距地铁 {{ m.metroDistanceM }}m</template>
              </p>
              <div class="m-bottom">
                <span v-if="Number(m.avgPrice) > 0" class="m-price">
                  <small class="m-price-label">人均</small><small>¥</small>{{ m.avgPrice }}
                </span>
                <span v-else class="m-price is-none">暂无人均</span>
                <div class="m-tags">
                  <span v-if="m.hasPrivateRoom === 1" class="chip">包间</span>
                  <span v-if="m.spicyLevel" class="chip chip-plain">辣度 {{ m.spicyLevel }}/3</span>
                </div>
              </div>
            </div>
          </article>
        </div>

        <div v-if="hasMore" class="load-more">
          <button class="btn-primary" :disabled="loadingMore" @click="load(false)">
            {{ loadingMore ? '加载中…' : '加载更多' }}
          </button>
        </div>
      </PageState>
    </div>

    <el-dialog v-model="announcementVisible" width="min(560px, 92vw)"
               :title="announcement?.title || '平台公告'">
      <p class="notice-content">{{ announcement?.content }}</p>
      <p v-if="announcement?.publishedAt" class="notice-time">
        发布于 {{ fmtNoticeTime(announcement.publishedAt) }}
      </p>
      <template #footer>
        <button class="btn-ghost" @click="announcementVisible = false">关闭</button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
/* ---------- 通栏黑块 ---------- */
.hero-inner {
  max-width: 1180px;
  margin: 0 auto;
  padding: 0 24px;
}
/* 标题第二句：荧光绿描边空心字，荧光绿只做这一处标题强调 */
.hero-outline { color: var(--lime); }
@supports (-webkit-text-stroke: 1px #000) {
  .hero-outline {
    color: transparent;
    -webkit-text-stroke: 2px var(--lime);
  }
}
.hero-entries {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px 16px;
  margin-top: 28px;
}
.hero-entry-hint {
  color: rgba(255, 255, 255, .56);
  font-size: 13px;
  letter-spacing: .04em;
}
/* 黑底上的描边按钮：白描边，hover 才上荧光绿 */
.hero-ghost {
  border-color: rgba(255, 255, 255, .82);
  color: #fff;
  background: transparent;
}
.hero-ghost:hover {
  background: var(--lime);
  border-color: var(--lime);
  color: var(--ink);
}

/* ---------- 数据带 ---------- */
.home-main { padding-top: 0; }
.stats-strip {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
  padding: 32px 0 24px;
  border-bottom: 2px solid var(--ink);
  margin-bottom: 28px;
}
.stats-strip .stat-num {
  font-size: 40px;
  padding: 0 8px;
}
.stats-strip .stat-label {
  margin-top: 8px;
  color: var(--ink-mute);
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .08em;
}

/* ---------- 平台公告条 ---------- */
.notice-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 0 0 24px;
  padding: 12px 16px;
}
.notice-tag {
  flex: 0 0 auto;
  padding: 4px 12px;
  background: var(--lime);
  color: var(--ink);
  font-size: 12px;
  font-weight: 800;
  letter-spacing: .08em;
}
.notice-title {
  flex: 1 1 auto;
  min-width: 0;
  padding: 0;
  border: none;
  background: none;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  text-align: left;
  color: var(--ink);
  font-family: var(--font-sans);
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
}
.notice-title:hover {
  text-decoration: underline;
  text-decoration-thickness: 2px;
  text-underline-offset: 4px;
  text-decoration-color: var(--lime);
}
.notice-more {
  flex: 0 0 auto;
  font-size: 13px;
  color: var(--ink-mute);
  letter-spacing: .04em;
}
.notice-content {
  margin: 0;
  font-size: 15px;
  line-height: 1.9;
  color: var(--ink-soft);
  white-space: pre-wrap;
  word-break: break-word;
}
.notice-time {
  margin: 16px 0 0;
  font-size: 13px;
  color: var(--ink-mute);
}

/* ---------- 活动横幅：黑块 + 右侧黑白图 ---------- */
.promo-banner {
  position: relative;
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  margin-bottom: 48px;
  border: 2px solid var(--ink);
  background: var(--ink);
  color: #fff;
  overflow: hidden;
}
.promo-banner.has-media { grid-template-columns: minmax(0, 1fr) 320px; }
.promo-banner.clickable { cursor: pointer; }
.promo-copy { padding: 32px; }
.promo-tag {
  display: inline-block;
  padding: 4px 12px;
  background: var(--lime);
  color: var(--ink);
  font-size: 12px;
  font-weight: 800;
  letter-spacing: .1em;
}
.promo-title {
  margin: 18px 0 0;
  font-family: var(--font-display);
  font-size: clamp(26px, 3.2vw, 40px);
  font-weight: 700;
  line-height: 1.25;
  color: #fff;
}
.promo-sub {
  margin: 12px 0 0;
  max-width: 560px;
  font-size: 15px;
  line-height: 1.8;
  color: rgba(255, 255, 255, .72);
}
.promo-foot {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px 20px;
  margin-top: 24px;
}
.promo-cta {
  padding-bottom: 4px;
  border-bottom: 2px solid var(--lime);
  color: var(--lime);
  font-size: 14px;
  font-weight: 700;
  letter-spacing: .06em;
}
.promo-dots {
  display: flex;
  gap: 8px;
  margin-left: auto;
}
.promo-dot {
  width: 12px;
  height: 12px;
  padding: 0;
  border: 1.5px solid rgba(255, 255, 255, .6);
  border-radius: 0;
  background: transparent;
  cursor: pointer;
  transition: background .16s ease;
}
.promo-dot.on {
  background: var(--lime);
  border-color: var(--lime);
}
.promo-media {
  border-left: 2px solid var(--ink);
  overflow: hidden;
}
.promo-img {
  display: block;
  width: 100%;
  height: 100%;
  min-height: 220px;
  object-fit: cover;
  filter: grayscale(1) contrast(1.05);
}

/* ---------- 店铺列表 ---------- */
.list-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  margin: 40px 0 20px;
  padding-bottom: 16px;
  border-bottom: 2px solid var(--ink);
}
.list-title {
  margin: 0;
  font-size: 32px;
  line-height: 1.2;
}
.list-count {
  font-size: 14px;
  color: var(--ink-mute);
  letter-spacing: .04em;
  font-variant-numeric: tabular-nums;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 28px;
}
.toolbar .chip {
  border-width: 2px;
  border-radius: 0;
  padding: 8px 16px;
  font-family: var(--font-sans);
  font-size: 14px;
  cursor: pointer;
}
.toolbar .chip.chip-plain {
  background: #fff;
  color: var(--ink);
  border-color: var(--ink);
}
.toolbar .chip:hover {
  background: var(--ink);
  color: var(--lime);
  border-color: var(--ink);
}
.toolbar .chip.chip-plain:hover {
  background: var(--lime);
  color: var(--ink);
  border-color: var(--ink);
}

/* 卡片封面：黑 / 荧光绿 / 浅灰三种色块 + 品类汉字，黑底绿字、绿底灰底黑字 */
.m-card {
  display: flex;
  flex-direction: column;
  transition: box-shadow .18s ease;
}
.m-card:hover { box-shadow: 12px 12px 0 var(--ink); }
.m-cover { height: 170px; }
.m-cover.tone-ink { background: var(--ink); }
.m-cover.tone-lime { background: var(--lime); }
.m-cover.tone-paper { background: var(--ink-4); }
.m-glyph {
  font-size: 32px;
  letter-spacing: .12em;
  padding-left: .12em;
}
.tone-ink .m-glyph { color: var(--lime); }
.tone-lime .m-glyph,
.tone-paper .m-glyph { color: var(--ink); }
.tone-ink .m-rating {
  background: var(--lime);
  color: var(--ink);
}
.tone-lime .m-rating,
.tone-paper .m-rating {
  background: var(--ink);
  color: var(--lime);
}
/* 收藏按钮本身由共享 FavoriteButton 提供黑白方钮样式，这里只放大封面上那颗心 */
.m-cover :deep(.fav-heart) { font-size: 19px; }
.m-fav {
  position: absolute;
  top: 12px;
  left: 12px;
  z-index: 3;
}
.m-body {
  display: flex;
  flex: 1;
  flex-direction: column;
}
.m-meta { font-size: 14px; }
.m-bottom {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: auto;
  padding-top: 16px;
}
.m-price {
  font-family: var(--font-sans);
  font-size: 26px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.02em;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.m-price small { margin-right: 2px; font-size: 14px; font-weight: 700; }
.m-price .m-price-label {
  margin-right: 6px;
  font-size: 12px;
  font-weight: 600;
  letter-spacing: .04em;
  color: var(--ink-mute);
}
.m-price.is-none {
  font-size: 14px;
  font-weight: 600;
  letter-spacing: 0;
  color: var(--ink-mute);
}
.m-tags { margin-top: 0; }
.m-tags .chip {
  padding: 4px 12px;
  font-size: 12px;
}

.load-more {
  margin-top: 40px;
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
  .stats-strip {
    gap: 8px;
    padding: 24px 0 20px;
  }
  .stats-strip .stat-num { font-size: 28px; }
  .list-title { font-size: 26px; }
  .promo-copy { padding: 24px; }
}

@media (max-width: 640px) {
  .stats-strip {
    gap: 4px;
    margin-bottom: 24px;
  }
  .stats-strip .stat-num {
    font-size: 23px;
    padding: 0 5px;
  }
  .stats-strip .stat-label {
    font-size: 12px;
    letter-spacing: .02em;
  }
  .promo-banner.has-media { grid-template-columns: minmax(0, 1fr); }
  .promo-media {
    border-left: 0;
    border-top: 2px solid var(--ink);
  }
  .promo-img {
    min-height: 150px;
    max-height: 180px;
  }
  .promo-dots { margin-left: 0; }
  .list-head { margin-top: 32px; }
  .list-title { font-size: 24px; }
  .m-cover { height: 140px; }
  .m-glyph { font-size: 28px; }
  .hero-outline { -webkit-text-stroke-width: 1.5px; }
}
</style>
