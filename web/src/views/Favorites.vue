<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { favoriteApi } from '../api'
import PageState from '../components/PageState.vue'
import { usePagedList } from '../composables/usePagedList'

const router = useRouter()
const tab = ref('MERCHANT')

const TABS = [
  { value: 'MERCHANT', label: '商家' },
  { value: 'PRODUCT', label: '套餐' }
]

// 商家/套餐字段不同，统一按 targetType 渲染；每页 12 个和商家列表一致
const { list, total, hasMore, loading, loadingMore, load } = usePagedList(
  (page, size) => favoriteApi.list({ targetType: tab.value, page, size }),
  12
)

const OPEN_STATUS = { 0: '待开业', 1: '营业中', 2: '已停业' }

const openText = (row) => OPEN_STATUS[row.openStatus] || '状态未知'
const merchantGone = (row) => row.merchantName == null
const merchantOpen = (row) => row.openStatus === 1
const productGone = (row) => row.productTitle == null
const productOnSale = (row) => row.productStatus === 1

// 点卡片跳详情：商家消失/停业不跳（详情接口对非营业中商家返回 404）；
// 套餐没有独立详情页，跳到它所属的商家详情，商家已删除时不跳。
function openTarget(row) {
  if (row.targetType === 'MERCHANT') {
    if (merchantOpen(row)) router.push('/merchants/' + row.targetId)
    return
  }
  if (row.merchantName != null && row.merchantId != null) {
    router.push('/merchants/' + row.merchantId)
  }
}

const canOpen = (row) => (row.targetType === 'MERCHANT'
  ? merchantOpen(row)
  : row.merchantName != null && row.merchantId != null)

function pick(value) {
  if (tab.value === value) return
  tab.value = value
  load(true)
}

async function remove(row) {
  try {
    await favoriteApi.remove(row.targetType, row.targetId)
  } catch {
    return
  }
  ElMessage.success('已取消收藏')
  list.value = list.value.filter((item) => item.favoriteId !== row.favoriteId)
  total.value = Math.max(0, total.value - 1)
  // 当前页被删空但后面还有收藏：补拉下一页，避免空状态挡住继续浏览
  if (!list.value.length && hasMore.value) await load(false)
}

onMounted(() => load(true))
</script>

<template>
  <div class="page">
    <section style="padding:40px 0 26px">
      <p class="eyebrow">Favorites</p>
      <h1 class="hero-title" style="font-size:clamp(30px,4vw,46px);margin-top:14px">
        我的<span class="gold-text">收藏</span>
      </h1>
      <p class="hero-sub">心动的店与套餐，都在这里。</p>
    </section>

    <div style="display:flex;gap:10px;align-items:center;margin-bottom:22px;flex-wrap:wrap">
      <span
        v-for="t in TABS"
        :key="t.value"
        class="chip"
        :class="{ 'chip-plain': tab !== t.value }"
        style="cursor:pointer"
        @click="pick(t.value)"
      >{{ t.label }}</span>
      <span class="dim" style="margin-left:auto">共 {{ loading ? '—' : total }} 个收藏</span>
    </div>

    <PageState
      :loading="loading"
      :empty="!list.length"
      :empty-text="tab === 'MERCHANT' ? '还没有收藏商家' : '还没有收藏套餐'"
    >
      <div class="fav-grid">
        <article
          v-for="row in list"
          :key="row.favoriteId"
          class="fav-card"
          :class="{ 'is-clickable': canOpen(row) }"
          @click="openTarget(row)"
        >
          <div class="fav-head">
            <span class="chip" :class="{ 'chip-plain': row.targetType !== 'MERCHANT' }">
              {{ row.targetType === 'MERCHANT' ? '商家' : '套餐' }}
            </span>
            <button class="btn-text danger" @click.stop="remove(row)">取消收藏</button>
          </div>

          <template v-if="row.targetType === 'MERCHANT'">
            <h3 class="fav-title" :class="{ 'is-gone': merchantGone(row) }">
              {{ merchantGone(row) ? '商家已下架或不存在' : row.merchantName }}
            </h3>
            <p class="fav-meta">
              <template v-if="!merchantGone(row)">
                {{ row.category || '未分类' }}
                <template v-if="row.address"> · {{ row.address }}</template>
              </template>
              <template v-else>该商家可能已被删除，可取消这条收藏</template>
            </p>
            <div class="fav-foot">
              <span class="fav-rating">
                {{ !merchantGone(row) && Number(row.rating) > 0 ? row.rating + ' 分' : '—' }}
              </span>
              <span class="chip" :class="{ 'chip-plain': !merchantOpen(row) }">
                {{ merchantGone(row) ? '已下架' : openText(row) }}
              </span>
            </div>
          </template>

          <template v-else>
            <h3 class="fav-title" :class="{ 'is-gone': productGone(row) }">
              {{ productGone(row) ? '套餐已下架或不存在' : row.productTitle }}
            </h3>
            <p class="fav-meta">
              <template v-if="!productGone(row)">
                {{ row.merchantName || '商家已不存在' }}
              </template>
              <template v-else>该套餐可能已被删除，可取消这条收藏</template>
            </p>
            <div class="fav-foot">
              <span class="fav-price"><small>¥</small>{{ row.price ?? '—' }}</span>
              <span class="chip" :class="{ 'chip-plain': !productOnSale(row) }">
                {{ productGone(row) ? '已下架' : (productOnSale(row) ? '在售' : '已下架') }}
              </span>
            </div>
          </template>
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
.fav-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
  gap: 20px;
}
.fav-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 20px 22px;
  border-radius: var(--r-lg);
  border: 1px solid var(--line);
  background: linear-gradient(180deg, var(--ink-3), var(--ink-2));
  transition: border-color .25s ease, transform .25s ease, box-shadow .25s ease;
}
.fav-card.is-clickable { cursor: pointer; }
.fav-card.is-clickable:hover {
  border-color: var(--line-2);
  transform: translateY(-2px);
  box-shadow: 0 18px 40px rgba(0, 0, 0, .55);
}
.fav-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.fav-title {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 17px;
  letter-spacing: .03em;
  line-height: 1.45;
}
.fav-title.is-gone { color: var(--text-3); }
.fav-meta {
  margin: 0;
  flex: 1;
  font-size: 12.5px;
  line-height: 1.8;
  color: var(--text-2);
}
.fav-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 4px;
}
.fav-rating {
  font-family: var(--font-serif);
  font-size: 15px;
  color: var(--gold-4);
}
.fav-price {
  font-family: var(--font-serif);
  font-size: 22px;
  line-height: 1;
  color: var(--gold-4);
}
.fav-price small {
  font-size: 12px;
  margin-right: 2px;
  opacity: .8;
}
</style>
