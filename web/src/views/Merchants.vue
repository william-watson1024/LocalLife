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

const covers = {
  '火锅': 'linear-gradient(135deg,#3a1a0f,#6d2c15 52%,#22100a)',
  '烧烤': 'linear-gradient(135deg,#2f1a10,#5c2f16 52%,#20110a)',
  '咖啡': 'linear-gradient(135deg,#241a09,#4a3512 52%,#170f05)',
  '江浙菜': 'linear-gradient(135deg,#101e1a,#1d3a31 52%,#0a1512)'
}
const glyphs = { '火锅': '🍲', '烧烤': '🍢', '咖啡': '☕', '江浙菜': '🥢' }
const cover = (c) => covers[c] || 'linear-gradient(135deg,#141419,#2a2a33 52%,#0d0d10)'
const glyph = (c) => glyphs[c] || '🍽'

const categories = computed(() => [...new Set(list.value.map((m) => m.category))])

async function load() {
  loading.value = true
  try {
    list.value = await api.merchants({ keyword: keyword.value, category: category.value })
  } finally {
    loading.value = false
  }
}

function pickCategory(c) {
  category.value = category.value === c ? '' : c
  load()
}

onMounted(load)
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
                  @keyup.enter="load" @clear="load" />
        <button class="btn-gold" @click="load">搜索</button>
      </div>

      <div class="hero-stats">
        <div>
          <div class="stat-num gold-text">{{ list.length }}</div>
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
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有找到符合条件的商家">
      <div class="m-grid">
        <article v-for="m in list" :key="m.id" class="m-card" @click="router.push('/merchants/' + m.id)">
          <div class="m-cover" :style="{ background: cover(m.category) }">
            <span class="m-glyph">{{ glyph(m.category) }}</span>
            <span class="m-rating">{{ m.rating }}</span>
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
    </PageState>
  </div>
</template>