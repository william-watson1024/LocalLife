<script setup>
import { onMounted, ref, watch } from 'vue'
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

    <div class="toolbar" style="display:flex;gap:10px;flex-wrap:wrap;align-items:center;margin-bottom:22px">
      <span class="chip" :class="{ 'chip-plain': category }" style="cursor:pointer" @click="pickCategory('')">全部</span>
      <span v-for="c in categories" :key="c" class="chip" :class="{ 'chip-plain': category !== c }"
            style="cursor:pointer" @click="pickCategory(c)">{{ c }}</span>
      <span class="dim" style="margin-left:auto">共 {{ total }} 家</span>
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
  </div>
</template>

<style scoped>
/* 收藏心形盖在封面上，用绝对定位避开右上角的评分胶囊 */
.m-fav {
  position: absolute;
  top: 12px;
  left: 12px;
  z-index: 3;
}
</style>
