<script setup>
import { computed, onMounted, ref, watch } from 'vue'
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

// 「加载更多」上写明还差几个，避免用户以为到底了
const restCount = computed(() => Math.max(0, total.value - list.value.length))

function search() {
  applied.value = { keyword: keyword.value.trim(), sort: sort.value }
  load(true)
}

function buy(p) {
  router.push('/checkout/' + p.id)
}

function openMerchant(p) {
  router.push('/merchants/' + p.merchantId)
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
  <div class="page p-page">
    <header class="p-head">
      <p class="eyebrow">今日在售</p>
      <h1 class="p-h1">今天，<span class="accent-text">吃点什么</span>。</h1>
      <p class="p-sub">明码标价，库存实时；下单即锁定，结算时优惠券自动抵扣。</p>
    </header>

    <!-- 筛选条：2px 黑边分格，最后一格放结果数，和海报里的表格线同一套语言 -->
    <div class="p-filter" role="search">
      <div class="p-cell p-search">
        <el-input v-model="keyword" placeholder="搜套餐名、菜品" clearable
                  @keyup.enter="search" @clear="search" />
      </div>
      <div class="p-cell p-sort">
        <el-select v-model="sort" aria-label="排序方式" @change="search">
          <el-option label="价格 · 由低到高" value="price-asc" />
          <el-option label="价格 · 由高到低" value="price-desc" />
          <el-option label="库存 · 优先" value="stock" />
        </el-select>
      </div>
      <button type="button" class="p-go" @click="search">搜索</button>
      <p class="p-count" aria-live="polite">
        <strong>{{ loading ? '—' : total }}</strong><span>个套餐</span>
      </p>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="没有找到套餐，换个词再搜搜">
      <div class="m-grid p-grid">
        <article v-for="p in list" :key="p.id" class="p-card p-item"
                 :class="{ 'is-out': p.stock <= 0 }"
                 tabindex="0" role="link" :aria-label="`查看「${p.title}」的商家`"
                 @click="openMerchant(p)" @keydown.enter.self="openMerchant(p)">
          <div class="p-body">
            <h3 class="p-title"><span>{{ p.title }}</span></h3>
            <p class="p-desc">{{ p.description }}</p>
            <div class="p-figures">
              <span class="p-price"><small>¥</small>{{ p.salePrice }}</span>
              <span class="p-origin">¥{{ p.originalPrice }}</span>
              <span v-if="p.stock <= 0" class="p-stamp is-out">售罄</span>
              <span v-else-if="p.stock <= 20" class="p-stamp is-low">仅剩 {{ p.stock }} 份</span>
              <span class="p-sold">已售 {{ p.soldCount }} 份</span>
            </div>
          </div>

          <div class="p-actions" :class="{ 'is-single': p.stock <= 0 }">
            <template v-if="p.stock > 0">
              <button type="button" class="p-act is-ghost" :disabled="!!adding[p.id]"
                      @click.stop="addToCart(p)">
                {{ adding[p.id] ? '加入中…' : '加入购物车' }}
              </button>
              <button type="button" class="p-act is-main" @click.stop="buy(p)">立即购买</button>
            </template>
            <button v-else type="button" class="p-act is-main" disabled>已售罄</button>
          </div>

          <FavoriteButton class="p-fav"
                          :active="favorites.isFavorite(p.id)"
                          :busy="!!favorites.busy[p.id]"
                          @toggle="favorites.toggle(p.id)" />
        </article>
      </div>

      <div v-if="hasMore" class="p-more">
        <button class="btn-ghost" :disabled="loadingMore" @click="load(false)">
          {{ loadingMore ? '加载中…' : `加载更多（还有 ${restCount} 个）` }}
        </button>
      </div>
    </PageState>
  </div>
</template>

<style scoped>
.p-page { padding-top: 36px; }

/* ---------- 标题区 ---------- */
.p-head { max-width: 720px; }
.p-h1 {
  margin: 16px 0 0;
  font-size: clamp(32px, 4.4vw, 46px);
  line-height: 1.14;
  letter-spacing: 0;
}
.p-sub { margin: 16px 0 0; color: var(--ink-mute); font-size: 15px; line-height: 1.8; }

/* ---------- 筛选条 ---------- */
.p-filter {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 212px 116px minmax(148px, auto);
  margin-top: 32px;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.p-cell {
  display: flex;
  align-items: center;
  min-width: 0;
  padding: 0 18px;
  border-right: 2px solid var(--ink);
}
/* 边框由格子本身提供，输入框自己的描边在这里要收掉，否则会出现双线 */
.p-cell :deep(.el-input__wrapper),
.p-cell :deep(.el-select__wrapper) {
  padding: 0;
  min-height: 0;
  background: transparent !important;
  box-shadow: none !important;
  border-radius: 0;
}
.p-cell :deep(.el-input__inner),
.p-cell :deep(.el-select__wrapper) { height: 56px; font-size: 15px; }
.p-cell :deep(.el-select__placeholder) { font-size: 15px; }
.p-cell :deep(.el-input__inner)::placeholder { color: var(--text-3); }

.p-go {
  border: 0;
  border-radius: 0;
  background: var(--ink);
  color: #fff;
  font-family: var(--font-sans);
  font-size: 15px;
  font-weight: 700;
  letter-spacing: .06em;
  cursor: pointer;
  transition: background .16s ease, color .16s ease;
}
.p-go:hover { background: var(--lime); color: var(--ink); }

.p-count {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 6px;
  min-height: 56px;
  margin: 0;
  padding: 0 16px;
}
.p-count strong {
  font-size: 24px;
  font-weight: 800;
  letter-spacing: -.02em;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}
.p-count span { font-size: 12px; color: var(--ink-mute); }

/* ---------- 套餐卡 ---------- */
.p-grid { margin-top: 24px; }

.p-item {
  padding: 0;
  min-height: 0;
  box-shadow: var(--sh-hard);
  cursor: pointer;
}
.p-body {
  display: flex;
  flex-direction: column;
  flex: 1;
  padding: 20px 20px 18px;
}
.p-title {
  margin: 0;
  padding-right: 52px; /* 给右上角的 36px 收藏按钮让位 */
  font-size: 21px;
  line-height: 1.35;
}
.p-title span { transition: box-shadow .16s ease; }
.p-item:hover .p-title span { box-shadow: inset 0 -.42em 0 var(--lime); }
.p-desc {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  min-height: 44px;
  margin: 10px 0 0;
  color: var(--ink-soft);
  font-size: 14px;
  line-height: 1.8;
}
.p-figures {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 16px;
}
.p-price {
  font-size: 26px;
  font-weight: 800;
  line-height: 1;
  letter-spacing: -.02em;
  font-variant-numeric: tabular-nums;
}
.p-price small { margin-right: 1px; font-size: 14px; font-weight: 700; }
.p-origin {
  font-size: 13px;
  color: var(--ink-mute);
  text-decoration: line-through;
  font-variant-numeric: tabular-nums;
}
.p-stamp {
  padding: 2px 7px;
  border: 1.5px solid var(--ink);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: .04em;
  line-height: 1.5;
  white-space: nowrap;
}
.p-stamp.is-low { background: var(--lime); }
.p-stamp.is-out { background: var(--ink); color: #fff; }
.p-sold {
  margin-left: auto;
  font-size: 12px;
  color: var(--ink-mute);
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}

.p-item.is-out .p-title,
.p-item.is-out .p-price { color: var(--ink-mute); }

/* 底部操作条与卡片同宽，2px 分隔线直接压在卡边上 */
.p-actions {
  display: grid;
  grid-template-columns: 1fr 1fr;
  border-top: 2px solid var(--ink);
}
.p-actions.is-single { grid-template-columns: 1fr; }
.p-act {
  height: 46px;
  border: 0;
  border-radius: 0;
  background: #fff;
  color: var(--ink);
  font-family: var(--font-sans);
  font-size: 14px;
  font-weight: 700;
  letter-spacing: .04em;
  cursor: pointer;
  transition: background .16s ease, color .16s ease;
}
.p-act.is-ghost { border-right: 2px solid var(--ink); }
.p-act.is-ghost:hover:not(:disabled) { background: var(--lime); }
.p-act.is-main { background: var(--ink); color: #fff; }
.p-act.is-main:hover:not(:disabled) { background: var(--lime); color: var(--ink); }
.p-act:disabled { opacity: .45; cursor: not-allowed; }
/* 售罄那条用中性灰，比把黑按钮压成半透明更清楚 */
.p-actions.is-single .p-act.is-main:disabled {
  opacity: 1;
  background: var(--ink-4);
  color: var(--ink-mute);
}

/* 收藏按钮已经是共享的黑白方钮（FavoriteButton），这里只负责摆到卡片右上角 */
.p-item .p-fav {
  position: absolute;
  top: 12px;
  right: 12px;
}

.p-more { display: flex; justify-content: center; margin-top: 32px; }

/* ---------- 响应式 ---------- */
@media (max-width: 1024px) {
  .p-filter { grid-template-columns: minmax(0, 1fr) 188px 104px minmax(148px, auto); }
}

@media (max-width: 820px) {
  .p-filter { grid-template-columns: minmax(0, 1fr) 112px; }
  .p-search { grid-column: 1 / -1; border-right: 0; border-bottom: 2px solid var(--ink); }
  .p-sort { grid-column: 1 / -1; border-right: 0; border-bottom: 2px solid var(--ink); }
  .p-count { grid-column: 1; grid-row: 3; border-right: 2px solid var(--ink); }
  .p-go { grid-column: 2; grid-row: 3; }
}

@media (max-width: 480px) {
  .p-head { max-width: none; }
  .p-sub { font-size: 14px; }
  .p-body { padding: 18px 16px 16px; }
  .p-title { font-size: 20px; padding-right: 52px; }
  .p-price { font-size: 24px; }
  .p-figures { gap: 6px; }
  .p-sold { font-size: 11px; }
  .p-act { height: 44px; font-size: 13px; }
}
</style>
