<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi, api } from '../api'
import PageState from '../components/PageState.vue'

/** 评价状态：0 显示、1 隐藏；隐藏后商家评分由后端按剩余可见评价重算。 */
const REVIEW_STATUS = {
  0: { text: '显示', cls: 'is-on' },
  1: { text: '隐藏', cls: 'is-hidden' }
}

const STATUS_OPTIONS = [
  { value: '', label: '全部状态' },
  { value: 0, label: '显示' },
  { value: 1, label: '隐藏' }
]

const RATING_OPTIONS = [1, 2, 3, 4, 5].map((n) => ({
  value: n,
  label: '★'.repeat(n) + '☆'.repeat(5 - n)
}))

// 内容超过两行左右才给「展开」，避免每行都出现切换按钮
const CONTENT_PREVIEW_LENGTH = 44

const keywordInput = ref('')
const keyword = ref('')
const merchantId = ref('')
const merchantOptions = ref([])
const merchantLoading = ref(false)
const rating = ref('')
const status = ref('')

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const error = ref('')
const updatingId = ref(null)
let loadSeq = 0
let merchantSeq = 0

const drawer = ref(false)
const detail = ref(null)
const actionError = ref('')

// 展开状态按评价 id 记，刷新列表后仍保留当前展开项
const expanded = reactive({})

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

function statusText(value) {
  return REVIEW_STATUS[value]?.text || (value == null ? '—' : value)
}

function statusCls(value) {
  return REVIEW_STATUS[value]?.cls || ''
}

function starCount(value) {
  return Math.max(0, Math.min(5, Number(value) || 0))
}

const stars = (value) => '★'.repeat(starCount(value))
const hollowStars = (value) => '☆'.repeat(5 - starCount(value))
const ratingText = (value) => (value == null || value === '' ? '—' : value)

/** 商家筛选只认正整数；远程下拉清空后可能是 '' / undefined */
function merchantParam() {
  if (merchantId.value === '' || merchantId.value == null) return undefined
  const n = Number(merchantId.value)
  return Number.isInteger(n) && n > 0 ? n : undefined
}

function currentParams() {
  return {
    merchantId: merchantParam(),
    rating: rating.value === '' ? undefined : rating.value,
    status: status.value === '' ? undefined : status.value,
    keyword: keyword.value || undefined,
    page: page.value,
    size: size.value
  }
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.reviews(currentParams())
    if (seq !== loadSeq) return
    list.value = Array.isArray(res?.records) ? res.records : []
    total.value = Number(res?.total || 0)
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '评价加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function searchMerchants(query) {
  const seq = ++merchantSeq
  merchantLoading.value = true
  try {
    const res = await api.adminMerchants({
      keyword: query || undefined,
      page: 1,
      size: 100
    })
    if (seq !== merchantSeq) return
    merchantOptions.value = (res?.records || []).map((m) => ({
      value: m.id,
      label: `${m.name}（#${m.id}）`
    }))
  } catch {
    // 下拉加载失败不影响评价列表；请求层已提示
  } finally {
    if (seq === merchantSeq) merchantLoading.value = false
  }
}

function search() {
  keyword.value = keywordInput.value.trim()
  page.value = 1
  load()
}

function reset() {
  keywordInput.value = ''
  keyword.value = ''
  merchantId.value = ''
  rating.value = ''
  status.value = ''
  page.value = 1
  load()
}

function refresh() {
  load()
}

/** 只看「显示」时把最后一条隐藏后，当前页可能越界，回退一页再拉 */
async function reloadAfterChange() {
  if (status.value !== '' && list.value.length === 1 && page.value > 1) page.value -= 1
  await load()
}

function onPage(p) {
  if (p === page.value) return
  page.value = p
  load()
}

function onSize(s) {
  if (s === size.value) return
  size.value = s
  page.value = 1
  load()
}

function canExpand(row) {
  const text = row?.content || ''
  return text.length > CONTENT_PREVIEW_LENGTH || text.includes('\n')
}

function isExpanded(row) {
  return !!expanded[row?.id]
}

function toggleExpand(row) {
  if (row?.id == null) return
  expanded[row.id] = !expanded[row.id]
}

function openDetail(row) {
  if (row?.id == null) return
  detail.value = { ...row }
  actionError.value = ''
  drawer.value = true
}

function closeDetail() {
  detail.value = null
  actionError.value = ''
}

/** 状态更新后把返回值合并进抽屉，列表刷新后再用列表里的最新行覆盖 */
function applyDetailUpdate(id, updated, target) {
  if (detail.value?.id !== id) return
  const patch = updated && typeof updated === 'object' ? updated : { status: target }
  detail.value = { ...detail.value, ...patch, status: patch.status ?? target }
}

function syncDetailFromList(id) {
  if (detail.value?.id !== id) return
  const fresh = list.value.find((r) => r.id === id)
  if (fresh) detail.value = { ...fresh }
}

async function toggleStatus(row) {
  if (row?.id == null) return
  // 0 显示 → 目标 1 隐藏；1 隐藏 → 目标 0 恢复
  const target = row.status === 1 ? 0 : 1
  const action = target === 1 ? '隐藏' : '恢复'
  const who = row.userNickname || '该用户'
  try {
    await ElMessageBox.confirm(
      target === 1
        ? `隐藏后「${who}」的这条评价将不再展示，商家评分会按剩余可见评价重算。确定隐藏？`
        : '恢复后这条评价会重新展示，商家评分会重新计算。确定恢复？',
      action + '评价',
      { confirmButtonText: '确定' + action, cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  if (updatingId.value !== null) return
  updatingId.value = row.id
  actionError.value = ''
  try {
    const updated = await adminApi.updateReviewStatus(row.id, target)
    ElMessage.success('已' + action)
    applyDetailUpdate(row.id, updated, target)
    await reloadAfterChange()
    syncDetailFromList(row.id)
  } catch (e) {
    const message = e?.message || (action + '失败，请稍后重试')
    // 可能已被其他管理员改动：列表回到真实状态；抽屉里的内容保留，只提示失败
    await load()
    syncDetailFromList(row.id)
    actionError.value = message
  } finally {
    updatingId.value = null
  }
}

onMounted(() => {
  searchMerchants('')
  load()
})
</script>

<template>
  <div class="page">
    <section class="head">
      <p class="eyebrow">Admin</p>
      <h1 class="hero-title" style="font-size:clamp(28px,4vw,42px);margin-top:14px">
        平台<span class="gold-text">评价</span>
      </h1>
      <p class="hero-sub">
        按商家、评分、状态和关键词筛选评价；隐藏违规内容或恢复展示，商家评分由后端重算。
      </p>
    </section>

    <div class="filters panel">
      <el-select v-model="merchantId" class="f-merchant" filterable remote clearable
                 :remote-method="searchMerchants" :loading="merchantLoading"
                 placeholder="全部商家（可搜索）">
        <el-option v-for="m in merchantOptions" :key="m.value"
                   :label="m.label" :value="m.value" />
      </el-select>

      <el-select v-model="rating" class="f-rating" placeholder="全部评分">
        <el-option v-for="r in RATING_OPTIONS" :key="r.value"
                   :label="r.label" :value="r.value" />
      </el-select>

      <el-select v-model="status" class="f-status" placeholder="全部状态">
        <el-option v-for="s in STATUS_OPTIONS" :key="String(s.value)"
                   :label="s.label" :value="s.value" />
      </el-select>

      <el-input v-model="keywordInput" class="f-keyword" placeholder="评价内容 / 用户昵称"
                clearable @keyup.enter="search" />

      <div class="filter-actions">
        <button class="btn-gold" @click="search">查询</button>
        <button class="btn-ghost" @click="reset">重置</button>
        <button class="btn-ghost" @click="refresh">刷新</button>
      </div>
    </div>

    <p v-if="error && list.length" class="error-bar">
      <span>{{ error }}（列表为上一次结果）</span>
      <button class="btn-text" @click="load">重试</button>
    </p>

    <div v-if="error && !list.length && !loading" class="reviews-error panel">
      <p class="reviews-error-title">评价加载失败</p>
      <p class="reviews-error-text">{{ error }}</p>
      <button class="btn-gold" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="没有符合条件的评价">
      <div class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="ID" width="70">
            <template #default="{ row }"><span class="mono">#{{ row.id }}</span></template>
          </el-table-column>

          <el-table-column label="用户" min-width="120">
            <template #default="{ row }">
              <div class="user-name">{{ row.userNickname || '—' }}</div>
              <div class="dim">#{{ row.userId }}</div>
            </template>
          </el-table-column>

          <el-table-column label="商家" min-width="130">
            <template #default="{ row }">
              <div class="merchant-name">{{ row.merchantName || '—' }}</div>
              <div class="dim">#{{ row.merchantId }}</div>
            </template>
          </el-table-column>

          <el-table-column label="商品" min-width="140">
            <template #default="{ row }">
              <div class="product-name">{{ row.productTitle || '—' }}</div>
              <div class="dim">#{{ row.productId }}</div>
            </template>
          </el-table-column>

          <el-table-column label="评分" width="125">
            <template #default="{ row }">
              <div class="rating-cell">
                <span class="stars">
                  <span class="stars-on">{{ stars(row.rating) }}</span><span class="stars-off">{{ hollowStars(row.rating) }}</span>
                </span>
                <span class="rating-num">{{ ratingText(row.rating) }}</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="内容" min-width="260">
            <template #default="{ row }">
              <template v-if="row.content">
                <div class="review-content" :class="{ expanded: isExpanded(row) }">
                  {{ row.content }}
                </div>
                <button v-if="canExpand(row)" class="btn-text content-toggle"
                        @click="toggleExpand(row)">
                  {{ isExpanded(row) ? '收起' : '展开' }}
                </button>
              </template>
              <span v-else class="dim">未填写文字评价</span>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <span class="status-pill" :class="statusCls(row.status)">
                {{ statusText(row.status) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="时间" width="165">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>

          <el-table-column label="操作" width="150" fixed="right">
            <template #default="{ row }">
              <button class="btn-ghost btn-sm" :class="{ 'is-danger': row.status !== 1 }"
                      :disabled="updatingId !== null" @click="toggleStatus(row)">
                {{ row.status === 1 ? '恢复' : '隐藏' }}
              </button>
              <button class="btn-ghost btn-sm" @click="openDetail(row)">详情</button>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </PageState>

    <div v-if="total > 0" class="pager">
      <el-pagination background layout="total, sizes, prev, pager, next"
                     :total="total" :current-page="page" :page-size="size"
                     :page-sizes="[10, 20, 50]"
                     @current-change="onPage" @size-change="onSize" />
    </div>

    <el-drawer v-model="drawer" :title="detail ? '评价详情 · #' + detail.id : '评价详情'"
               size="min(560px, 92vw)" @closed="closeDetail">
      <div v-if="detail" class="drawer-body">
        <div class="drawer-head">
          <strong class="drawer-name">评价 #{{ detail.id }}</strong>
          <span class="status-pill" :class="statusCls(detail.status)">
            {{ statusText(detail.status) }}
          </span>
        </div>

        <el-descriptions :column="1" border>
          <el-descriptions-item label="用户">
            {{ detail.userNickname || '—' }}
            <span class="dim">· #{{ detail.userId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="商家">
            {{ detail.merchantName || '—' }}
            <span class="dim">· #{{ detail.merchantId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="商品">
            {{ detail.productTitle || '—' }}
            <span class="dim">· #{{ detail.productId }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="评分">
            <span class="stars">
              <span class="stars-on">{{ stars(detail.rating) }}</span><span class="stars-off">{{ hollowStars(detail.rating) }}</span>
            </span>
            <span class="rating-num">{{ ratingText(detail.rating) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            <span class="status-pill" :class="statusCls(detail.status)">
              {{ statusText(detail.status) }}
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="评价时间">{{ fmt(detail.createdAt) }}</el-descriptions-item>
        </el-descriptions>

        <section class="content-block">
          <h3>评价内容</h3>
          <p v-if="detail.content" class="content-full">{{ detail.content }}</p>
          <p v-else class="content-full is-empty">只打了星，没有写文字</p>
        </section>

        <p v-if="actionError" class="action-error">{{ actionError }}</p>

        <div class="drawer-actions">
          <button class="btn-ghost" :class="{ 'is-danger': detail.status !== 1 }"
                  :disabled="updatingId !== null" @click="toggleStatus(detail)">
            {{ detail.status === 1 ? '恢复评价' : '隐藏评价' }}
          </button>
          <span class="dim">隐藏后该评价不再展示，商家评分由后端按剩余可见评价重算。</span>
        </div>
      </div>

      <div v-else class="detail-empty">
        <span>◇</span>
        <p>暂无评价详情</p>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.head { padding: 10px 0 22px; }
.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  padding: 14px 16px;
  margin-bottom: 18px;
}
.f-merchant { flex: 0 0 240px; width: 240px; }
.f-rating { flex: 0 0 130px; width: 130px; }
.f-status { flex: 0 0 120px; width: 120px; }
.f-keyword { flex: 0 0 200px; width: 200px; }
.filter-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-left: auto;
  flex: 0 0 auto;
  flex-wrap: wrap;
}
.table-wrap { overflow-x: auto; }
.table-wrap .btn-ghost { white-space: nowrap; }
.table-wrap .btn-ghost + .btn-ghost { margin-left: 8px; }
.mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  letter-spacing: .02em;
  color: var(--text-2);
  white-space: nowrap;
}
.user-name { font-size: 13px; }
.merchant-name { font-family: var(--font-serif); font-size: 14px; letter-spacing: .02em; }
.product-name {
  display: block;
  max-width: 190px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rating-cell { display: flex; align-items: center; gap: 7px; }
.stars { white-space: nowrap; letter-spacing: .5px; font-size: 12px; }
.stars-on { color: var(--gold-4); }
.stars-off { color: var(--line-2); }
.rating-num { color: var(--text-2); font-family: var(--font-serif); font-size: 13px; }
.review-content {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  line-height: 1.7;
  font-size: 12.5px;
  color: var(--text-2);
  white-space: pre-wrap;
  word-break: break-word;
}
.review-content.expanded {
  display: block;
  overflow: visible;
  color: var(--text-1);
}
.content-toggle {
  padding: 2px 0 0;
  font-size: 11.5px;
  color: var(--gold-4);
}
.status-pill.is-on {
  color: var(--ok);
  background: rgba(127, 174, 106, .1);
  border-color: rgba(127, 174, 106, .3);
}
.status-pill.is-hidden {
  color: var(--text-3);
  background: rgba(255, 255, 255, .03);
  border-color: rgba(255, 255, 255, .08);
}
.btn-ghost.is-danger { color: var(--danger); border-color: rgba(217, 83, 79, .35); }
.btn-ghost.is-danger:hover { background: rgba(217, 83, 79, .08); border-color: var(--danger); }
.btn-ghost[disabled] { opacity: .4; cursor: not-allowed; }
.error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 0 14px;
  padding: 10px 16px;
  border: 1px solid rgba(217, 83, 79, .32);
  border-radius: var(--r-sm);
  background: rgba(217, 83, 79, .07);
  font-size: 12px;
  color: #e6a5a3;
}
.reviews-error { padding: 44px 28px; text-align: center; }
.reviews-error-title {
  margin: 0;
  font-family: var(--font-serif);
  font-size: 20px;
  letter-spacing: .06em;
}
.reviews-error-text { margin: 10px 0 20px; font-size: 12.5px; color: var(--text-3); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }

/* ---------- 详情抽屉 ---------- */
.drawer-body { min-height: 220px; }
.drawer-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}
.drawer-name { font-family: var(--font-serif); font-size: 22px; letter-spacing: .04em; }
.content-block {
  margin-top: 18px;
  padding: 16px 18px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: rgba(255, 255, 255, .015);
}
.content-block h3 {
  margin: 0 0 10px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .12em;
  color: var(--text-2);
}
.content-full {
  margin: 0;
  font-size: 13px;
  line-height: 1.9;
  color: var(--text-1);
  white-space: pre-wrap;
  word-break: break-word;
}
.content-full.is-empty { color: var(--text-3); }
.action-error {
  margin: 16px 0 0;
  padding: 9px 12px;
  border: 1px solid rgba(217, 83, 79, .32);
  border-radius: var(--r-sm);
  background: rgba(217, 83, 79, .07);
  font-size: 12px;
  color: #e6a5a3;
}
.drawer-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px solid var(--line);
}
.detail-empty { padding: 46px 0; text-align: center; }
.detail-empty span { font-size: 30px; opacity: .35; }
.detail-empty p { margin: 12px 0 0; font-size: 11.5px; letter-spacing: .16em; color: var(--text-3); }

@media (max-width: 900px) {
  .f-merchant, .f-rating, .f-status, .f-keyword { flex: 1 1 100%; width: 100%; }
  .filter-actions { flex: 1 1 100%; margin-left: 0; width: 100%; }
  .filter-actions .btn-gold, .filter-actions .btn-ghost { flex: 1; }
}
</style>
