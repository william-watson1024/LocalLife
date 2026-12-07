<script setup>
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api, cartApi } from '../api'
import { auth } from '../store/auth'
import { cart } from '../store/cart'
import FavoriteButton from '../components/FavoriteButton.vue'
import PageState from '../components/PageState.vue'
import { useFavoriteState } from '../composables/useFavorites'
import { usePagedList } from '../composables/usePagedList'

const route = useRoute()
const router = useRouter()
const keyword = ref('')
const sort = ref('price-asc')
// 已提交的查询条件：输入框改了但没点搜索时，翻页仍按上一次的条件，不能把两组结果拼在一起
const applied = ref({ keyword: '', sort: 'price-asc' })

// 排序交给服务端：分页之后在前端排只是把当前页重排一遍，第二页会接错
const { list, total, hasMore, loading, loadingMore, load } = usePagedList(
  (page, size) => api.products({ keyword: applied.value.keyword, sort: applied.value.sort, page, size }),
  20
)

// 心形状态按当前页批量拉取；切搜索/排序后 watch 会按新列表重新拉
const favorites = useFavoriteState('PRODUCT')
watch(list, (rows) => favorites.loadStatus(rows.map((p) => p.id)), { immediate: true })

function search() {
  applied.value = { keyword: keyword.value.trim(), sort: sort.value }
  load(true)
}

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

onMounted(() => load(true))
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
                @keyup.enter="search" @clear="search" />
      <el-select v-model="sort" size="large" style="width:170px" @change="search">
        <el-option label="价格 · 由低到高" value="price-asc" />
        <el-option label="价格 · 由高到低" value="price-desc" />
        <el-option label="库存 · 优先" value="stock" />
      </el-select>
      <button class="btn-ghost" @click="search">刷新</button>
      <span class="dim" style="margin-left:auto">共 {{ loading ? '—' : total }} 个套餐</span>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有找到套餐">
      <div class="m-grid">
        <article v-for="p in list" :key="p.id" class="p-card" style="cursor:pointer"
                 @click="router.push('/merchants/' + p.merchantId)">
          <div style="display:flex;justify-content:space-between;gap:12px;align-items:flex-start">
            <h3 class="p-title">{{ p.title }}</h3>
            <div style="display:flex;align-items:center;gap:8px;flex:0 0 auto">
              <FavoriteButton
                :active="favorites.isFavorite(p.id)"
                :busy="!!favorites.busy[p.id]"
                @toggle="favorites.toggle(p.id)"
              />
              <span class="chip" :class="{ 'chip-plain': p.stock <= 0 }">{{ p.stock > 0 ? '有货' : '售罄' }}</span>
            </div>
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
                    :disabled="!!adding[p.id]" @click.stop="addToCart(p)">
              {{ adding[p.id] ? '加入中…' : '加入购物车' }}
            </button>
            <button class="btn-gold" style="flex:1;padding:9px 0;font-size:12px"
                    @click.stop="buy(p)">
              立即购买
            </button>
          </div>
          <button v-else class="btn-gold" style="width:100%;margin-top:16px;padding:9px 0;font-size:12px"
                  disabled>
            已售罄
          </button>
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
