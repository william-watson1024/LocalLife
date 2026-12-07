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

const covers = {
  '火锅': 'linear-gradient(135deg,#3a1a0f,#6d2c15 52%,#22100a)',
  '烧烤': 'linear-gradient(135deg,#2f1a10,#5c2f16 52%,#20110a)',
  '咖啡': 'linear-gradient(135deg,#241a09,#4a3512 52%,#170f05)',
  '江浙菜': 'linear-gradient(135deg,#101e1a,#1d3a31 52%,#0a1512)'
}
const glyphs = { '火锅': '🍲', '烧烤': '🍢', '咖啡': '☕', '江浙菜': '🥢' }
const cover = (c) => covers[c] || 'linear-gradient(135deg,#141419,#2a2a33 52%,#0d0d10)'
const glyph = (c) => glyphs[c] || '🍽'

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
  <div class="page">
    <section class="hero">
      <p class="eyebrow">Curated local dining</p>
      <h1 class="hero-title">
        城中<span class="gold-text">甄选</span>，<br />一席一店皆有名堂
      </h1>
      <p class="hero-sub">
        从火锅到底蕴江浙菜，从手冲咖啡到炭火烧烤。每一家都经过品控，每一单都可追溯。
      </p>

      <div class="hero-search">
        <el-input v-model="keyword" size="large" placeholder="搜店名、品类、街区" clearable
                  @keyup.enter="search" @clear="search" />
        <button class="btn-gold" @click="search">搜索</button>
      </div>

      <!-- 商家入口：商户端是独立登录态，首页给一个直达工作台（未登录时先显示商户登录）。 -->
      <div class="hero-entries">
        <button type="button" class="btn-ghost" @click="router.push('/merchant/verify')">
          商家端登录
        </button>
      </div>

      <div class="hero-stats">
        <div>
          <div class="stat-num gold-text">{{ total }}</div>
          <div class="stat-label">在营商家</div>
        </div>
        <div>
          <div class="stat-num gold-text">24h</div>
          <div class="stat-label">小时营业</div>
        </div>
        <div>
          <div class="stat-num gold-text">4.6</div>
          <div class="stat-label">平均评分</div>
        </div>
      </div>
    </section>

    <div v-if="announcement" class="notice-bar panel">
      <span class="notice-tag">公告</span>
      <button type="button" class="notice-title" @click="announcementVisible = true">
        {{ announcement.title }}
      </button>
      <span class="notice-more">查看</span>
    </div>

    <div v-if="activeBanner" class="promo-banner" :class="{ clickable: !!activeBanner.linkUrl }"
         @click="openLink(activeBanner.linkUrl)">
      <img v-if="activeBanner.imageUrl && !bannerImgError" class="promo-img"
           :src="activeBanner.imageUrl" :alt="activeBanner.title"
           @error="bannerImgError = true" />
      <div class="promo-copy">
        <p class="promo-eyebrow">平台活动</p>
        <h2 class="promo-title">{{ activeBanner.title }}</h2>
        <p v-if="activeBanner.subtitle" class="promo-sub">{{ activeBanner.subtitle }}</p>
        <span v-if="activeBanner.linkUrl" class="promo-cta">了解详情 →</span>
      </div>
      <div v-if="banners.length > 1" class="promo-dots" @click.stop>
        <button v-for="(b, i) in banners" :key="b.id ?? i" type="button"
                class="promo-dot" :class="{ on: i === bannerIndex }"
                :aria-label="'查看第 ' + (i + 1) + ' 个活动'"
                @click="bannerIndex = i" />
      </div>
    </div>

    <div class="toolbar" style="display:flex;gap:10px;flex-wrap:wrap;align-items:center;margin-bottom:22px">
      <span class="chip" :class="{ 'chip-plain': category }" style="cursor:pointer" @click="pickCategory('')">全部</span>
      <span v-for="c in categories" :key="c" class="chip" :class="{ 'chip-plain': category !== c }"
            style="cursor:pointer" @click="pickCategory(c)">{{ c }}</span>
      <span class="dim" style="margin-left:auto">共 {{ loading ? '—' : total }} 家</span>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有找到符合条件的商家">
      <div class="m-grid">
        <article v-for="m in list" :key="m.id" class="m-card" @click="router.push('/merchants/' + m.id)">
          <div class="m-cover" :style="{ background: cover(m.category) }">
            <FavoriteButton
              class="m-fav"
              :active="favorites.isFavorite(m.id)"
              :busy="!!favorites.busy[m.id]"
              @toggle="favorites.toggle(m.id)"
            />
            <span class="m-glyph">{{ glyph(m.category) }}</span>
            <span class="m-rating">{{ Number(m.rating) > 0 ? m.rating : '暂无评分' }}</span>
          </div>
          <div class="m-body">
            <h3 class="m-name">{{ m.name }}</h3>
            <p class="m-meta">{{ m.category }} · 人均 ¥{{ m.avgPrice }}</p>
            <div class="m-tags">
              <span v-if="m.hasPrivateRoom === 1" class="chip">包间</span>
              <span v-if="m.metroDistanceM" class="chip chip-plain">地铁 {{ m.metroDistanceM }}m</span>
              <span v-if="m.spicyLevel" class="chip chip-plain">辣度 {{ m.spicyLevel }}/3</span>
            </div>
          </div>
        </article>
      </div>

      <div v-if="hasMore" style="text-align:center;margin-top:28px">
        <button class="btn-ghost" :disabled="loadingMore" @click="load(false)">
          {{ loadingMore ? '加载中…' : '加载更多' }}
        </button>
      </div>
    </PageState>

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
/* 首页给商家一个直达工作台的入口，和搜索框保持同一左边界 */
.hero-entries {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 20px;
}

/* 收藏心形盖在封面上，用绝对定位避开右上角的评分胶囊 */
.m-fav {
  position: absolute;
  top: 12px;
  left: 12px;
  z-index: 3;
}

/* ---------- 平台公告条 ---------- */
.notice-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 0 0 20px;
  padding: 10px 16px;
}
.notice-tag {
  flex: 0 0 auto;
  padding: 2px 9px;
  border: 1px solid var(--line-2);
  border-radius: 999px;
  background: rgba(201, 162, 39, .08);
  color: var(--gold-4);
  font-size: 10px;
  letter-spacing: .14em;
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
  color: var(--text-2);
  font-size: 13px;
  letter-spacing: .04em;
  cursor: pointer;
  transition: color .2s ease;
}
.notice-title:hover { color: var(--gold-4); }
.notice-more { flex: 0 0 auto; font-size: 11px; color: var(--text-3); letter-spacing: .1em; }
.notice-content {
  margin: 0;
  font-size: 13.5px;
  line-height: 2;
  color: var(--text-1);
  white-space: pre-wrap;
  word-break: break-word;
}
.notice-time { margin: 16px 0 0; font-size: 11.5px; color: var(--text-3); }

/* ---------- 活动横幅 ---------- */
.promo-banner {
  position: relative;
  display: flex;
  align-items: flex-end;
  min-height: 190px;
  margin-bottom: 22px;
  overflow: hidden;
  border: 1px solid var(--line);
  border-radius: var(--r-lg);
  background:
    radial-gradient(560px 240px at 85% 10%, rgba(201, 162, 39, .18), transparent 70%),
    linear-gradient(120deg, var(--ink-3), var(--ink-1));
}
.promo-banner.clickable { cursor: pointer; }
.promo-img {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.promo-banner::after {
  content: "";
  position: absolute;
  inset: 0;
  background:
    linear-gradient(90deg, rgba(5, 5, 6, .88) 0%, rgba(5, 5, 6, .55) 48%, rgba(5, 5, 6, .18) 100%),
    linear-gradient(0deg, rgba(5, 5, 6, .72), transparent 62%);
}
.promo-copy {
  position: relative;
  z-index: 2;
  max-width: 660px;
  padding: 28px 30px;
}
.promo-eyebrow {
  margin: 0;
  font-size: 10px;
  letter-spacing: .3em;
  color: var(--gold-3);
  text-transform: uppercase;
}
.promo-title {
  margin: 12px 0 0;
  font-family: var(--font-serif);
  font-size: clamp(22px, 3vw, 32px);
  line-height: 1.3;
  letter-spacing: .03em;
}
.promo-sub {
  margin: 10px 0 0;
  max-width: 540px;
  font-size: 13px;
  line-height: 1.9;
  color: var(--text-2);
}
.promo-cta {
  display: inline-block;
  margin-top: 18px;
  padding-bottom: 2px;
  border-bottom: 1px solid var(--line-2);
  color: var(--gold-4);
  font-size: 12px;
  letter-spacing: .12em;
}
.promo-dots {
  position: absolute;
  right: 20px;
  bottom: 18px;
  z-index: 3;
  display: flex;
  gap: 8px;
}
.promo-dot {
  width: 8px;
  height: 8px;
  padding: 0;
  border: 1px solid rgba(240, 217, 139, .65);
  border-radius: 50%;
  background: transparent;
  cursor: pointer;
  transition: background .2s ease;
}
.promo-dot.on { background: var(--gold-4); }

@media (max-width: 640px) {
  .promo-banner { min-height: 160px; }
  .promo-copy { padding: 22px 20px; }
}
</style>
