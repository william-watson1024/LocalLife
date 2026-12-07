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
    <header class="fav-page-head">
      <p class="eyebrow">收藏夹</p>
      <h1 class="fav-page-title">我的<span class="accent-text">收藏</span></h1>
      <p class="fav-page-sub">心动的店与套餐，都在这里。</p>
    </header>

    <div class="fav-filters">
      <button
        v-for="t in TABS"
        :key="t.value"
        type="button"
        class="chip fav-chip"
        :class="{ 'chip-plain': tab !== t.value }"
        @click="pick(t.value)"
      >{{ t.label }}</button>
      <span class="fav-count">共 <b>{{ loading ? '—' : total }}</b> 个收藏</span>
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
          <div class="fav-card-head">
            <span class="fav-type">{{ row.targetType === 'MERCHANT' ? '商家' : '套餐' }}</span>
            <button class="btn-text danger fav-remove" @click.stop="remove(row)">取消收藏</button>
          </div>

          <template v-if="row.targetType === 'MERCHANT'">
            <h3 class="fav-name" :class="{ 'is-gone': merchantGone(row) }">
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
              <span class="fav-state" :class="{ 'is-off': !merchantOpen(row) }">
                {{ merchantGone(row) ? '已下架' : openText(row) }}
              </span>
            </div>
          </template>

          <template v-else>
            <h3 class="fav-name" :class="{ 'is-gone': productGone(row) }">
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
              <span class="fav-state" :class="{ 'is-off': !productOnSale(row) }">
                {{ productGone(row) ? '已下架' : (productOnSale(row) ? '在售' : '已下架') }}
              </span>
            </div>
          </template>
        </article>
      </div>

      <div v-if="hasMore" class="fav-more">
        <button class="btn-ghost" :disabled="loadingMore" @click="load(false)">
          {{ loadingMore ? '加载中…' : '加载更多' }}
        </button>
      </div>
    </PageState>
  </div>
</template>

<style scoped>
.fav-page-head { padding: 8px 0 28px; }
.fav-page-title {
  margin: 16px 0 0;
  font-size: clamp(32px, 4vw, 44px);
  line-height: 1.15;
}
.fav-page-sub { margin: 12px 0 0; font-size: 15px; line-height: 1.8; color: var(--ink-mute); }

.fav-filters {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 24px;
}
.fav-chip {
  padding: 8px 16px;
  border: 2px solid var(--ink);
  font-family: var(--font-sans);
  font-size: 14px;
  cursor: pointer;
}
.fav-chip.chip-plain { border-color: var(--ink); background: #fff; color: var(--ink); }
.fav-chip.chip-plain:hover { background: var(--lime); }
.fav-count {
  margin-left: auto;
  font-size: 14px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.fav-count b { color: var(--ink); font-size: 16px; }

.fav-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
  gap: 24px;
}
/* 展示卡片：2px 黑描边 + 8px 硬投影，悬浮只做硬位移，不发光不上浮 */
.fav-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 20px 24px;
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--ink-1);
  box-shadow: var(--sh-hard);
  transition: transform .16s ease;
}
.fav-card.is-clickable { cursor: pointer; }
.fav-card.is-clickable:hover { transform: translate(-2px, -2px); }
.fav-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.fav-type {
  padding: 2px 8px;
  background: var(--ink);
  color: #fff;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .06em;
}
.fav-remove { padding: 4px 0; font-size: 14px; }
.fav-name {
  margin: 0;
  font-size: 19px;
  line-height: 1.4;
  letter-spacing: .01em;
  overflow-wrap: anywhere;
}
.fav-name.is-gone { color: var(--ink-mute); }
.fav-meta {
  margin: 0;
  flex: 1;
  font-size: 14px;
  line-height: 1.75;
  color: var(--ink-soft);
}
.fav-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--line);
}
.fav-rating {
  font-family: var(--font-sans);
  font-size: 16px;
  font-weight: 700;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.fav-price {
  display: inline-flex;
  align-items: baseline;
  gap: 2px;
  padding: 2px 8px;
  border: 1.5px solid var(--ink);
  background: var(--lime);
  font-family: var(--font-sans);
  font-size: 24px;
  font-weight: 800;
  line-height: 1.25;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
}
.fav-price small { font-size: 13px; font-weight: 700; }
.fav-state {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 2px 8px;
  border: 1.5px solid var(--ink);
  font-size: 12px;
  font-weight: 700;
  color: var(--ink);
  white-space: nowrap;
}
.fav-state::before {
  content: "";
  width: 6px;
  height: 6px;
  background: var(--lime);
  border: 1px solid var(--ink);
}
.fav-state.is-off { color: var(--ink-mute); border-color: var(--line-2); }
.fav-state.is-off::before { background: var(--ink-4); border-color: var(--line-2); }
.fav-more { text-align: center; margin-top: 32px; }

@media (max-width: 900px) {
  .fav-count { margin-left: 0; width: 100%; }
}
@media (max-width: 430px) {
  .fav-page-head { padding-bottom: 24px; }
  .fav-grid { grid-template-columns: 1fr; }
  .fav-card { padding: 16px; }
}
</style>
