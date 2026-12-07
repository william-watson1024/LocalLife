<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import { usePagedList } from '../composables/usePagedList'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)
// 店员只能上下架（售罄），新增/编辑菜品是店长专属；后端也会按角色拒绝
const isOwner = computed(() => merchantAuth.staff?.role === 1)
const tab = ref('all')

const {
  list, total, hasMore, loading, loadingMore, load
} = usePagedList(
  (page, size) => merchantApi.products({
    page,
    size,
    status: tab.value === 'all' ? undefined : tab.value
  }),
  10
)

const dialog = ref(false)
const submitting = ref(false)
const editingId = ref(null)
const form = ref(newForm())

function newForm() {
  return {
    title: '',
    description: '',
    originalPrice: 39.9,
    salePrice: 29.9,
    stock: 100,
    status: 1
  }
}

const dialogTitle = computed(() => (editingId.value ? '编辑菜品' : '新增菜品'))

function loadList() {
  load(true)
}

function pickTab(value) {
  if (tab.value === value) return
  tab.value = value
  load(true)
}

function openCreate() {
  editingId.value = null
  form.value = newForm()
  dialog.value = true
}

function openEdit(row) {
  editingId.value = row.id
  form.value = {
    title: row.title || '',
    description: row.description || '',
    originalPrice: Number(row.originalPrice),
    salePrice: Number(row.salePrice),
    stock: Number(row.stock),
    status: row.status === 1 ? 1 : 0
  }
  dialog.value = true
}

// 后端 @Digits 只认最多两位小数；这里按十进制字符串判断，避免浮点数尾差误伤
function isPrice(value) {
  const n = Number(value)
  return Number.isFinite(n) && n > 0 && /^\d+(\.\d{1,2})?$/.test(String(n))
}

function validate() {
  const f = form.value
  const title = String(f.title || '').trim()
  if (!title) return '请输入菜名'
  if (title.length > 64) return '菜名最多 64 个字符'
  if (String(f.description || '').length > 255) return '描述最多 255 个字符'
  if (!isPrice(f.originalPrice)) return '原价必须大于 0 且最多两位小数'
  if (!isPrice(f.salePrice)) return '售价必须大于 0 且最多两位小数'
  if (Number(f.salePrice) > Number(f.originalPrice)) return '售价不能高于原价'
  const stock = Number(f.stock)
  if (!Number.isInteger(stock) || stock < 0) return '库存必须是不小于 0 的整数'
  if (stock > 999999) return '库存不能超过 999999'
  return ''
}

async function submit() {
  if (submitting.value) return
  const error = validate()
  if (error) return ElMessage.warning(error)

  const f = form.value
  const payload = {
    title: f.title.trim(),
    description: String(f.description || '').trim(),
    originalPrice: Number(f.originalPrice),
    salePrice: Number(f.salePrice),
    stock: Number(f.stock)
  }

  submitting.value = true
  try {
    if (editingId.value) {
      await merchantApi.updateProduct(editingId.value, payload)
      ElMessage.success('菜品已保存')
    } else {
      await merchantApi.createProduct({ ...payload, status: Number(f.status) })
      ElMessage.success('菜品已创建')
    }
    dialog.value = false
    await loadList()
  } catch { /* 已提示 */ } finally {
    submitting.value = false
  }
}

async function toggleStatus(row) {
  const next = row.status === 1 ? 0 : 1
  const action = next === 1 ? '上架' : '下架'
  const tip = next === 1
    ? '上架后顾客可以在本店看到并购买这道菜，确认上架？'
    : '下架后顾客将不能再看到或购买这道菜，已产生的订单不受影响，确认下架？'
  try {
    await ElMessageBox.confirm(tip, `${action}「${row.title}」`, {
      confirmButtonText: action,
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await merchantApi.updateProductStatus(row.id, next)
    ElMessage.success(`${action}成功`)
    await loadList()
  } catch { /* 已提示 */ }
}

const money = (value) => Number(value || 0).toFixed(2)

onMounted(() => {
  if (loggedIn.value) loadList()
})
</script>

<template>
  <MerchantShell wide>
    <MerchantLogin v-if="!loggedIn" @success="loadList" />

    <template v-else>
      <section class="mp-head">
        <p class="eyebrow">Menu</p>
        <h1 class="mp-title">本店菜品</h1>
        <p class="mp-sub">查看和管理本店的全部菜品（含已下架）。下架后顾客端立即不可见，已产生的订单不受影响。</p>

        <div class="mp-actions">
          <div class="mp-tabs">
            <span class="chip" :class="{ 'chip-plain': tab !== 'all' }" @click="pickTab('all')">全部</span>
            <span class="chip" :class="{ 'chip-plain': tab !== '1' }" @click="pickTab('1')">在售</span>
            <span class="chip" :class="{ 'chip-plain': tab !== '0' }" @click="pickTab('0')">已下架</span>
          </div>
          <button v-if="isOwner" class="btn-gold mp-create" @click="openCreate">新增菜品</button>
        </div>
      </section>

      <PageState :loading="loading" :empty="!list.length"
                 :empty-text="isOwner ? '还没有菜品，新增一道开始' : '还没有菜品'">
        <div class="mp-table-wrap">
          <table class="mp-table">
            <thead>
              <tr>
                <th>菜名</th>
                <th>售价 / 原价</th>
                <th>库存</th>
                <th>已售</th>
                <th>状态</th>
                <th style="text-align:right">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in list" :key="row.id">
                <td>
                  <div class="mp-name">{{ row.title }}</div>
                  <div v-if="row.description" class="mp-desc">{{ row.description }}</div>
                </td>
                <td>
                  <div class="mp-price">¥{{ money(row.salePrice) }}</div>
                  <div class="mp-dim mp-original">原价 ¥{{ money(row.originalPrice) }}</div>
                </td>
                <td>
                  <span :class="{ 'mp-low': Number(row.stock) <= 0 }">{{ row.stock }}</span>
                  <div v-if="Number(row.stock) <= 0" class="mp-dim">已售罄</div>
                </td>
                <td>{{ row.soldCount || 0 }}</td>
                <td>
                  <span class="status-pill" :class="row.status === 1 ? 'status-20' : 'status-60'">
                    {{ row.status === 1 ? '在售' : '已下架' }}
                  </span>
                </td>
                <td style="text-align:right">
                  <div class="mp-ops">
                    <button class="btn-ghost btn-sm" @click="toggleStatus(row)">
                      {{ row.status === 1 ? '下架' : '上架' }}
                    </button>
                    <button v-if="isOwner" class="btn-ghost btn-sm" @click="openEdit(row)">编辑</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="hasMore" class="mp-more">
          <button class="btn-ghost" :disabled="loadingMore" @click="load(false)">
            {{ loadingMore ? '加载中…' : `加载更多（共 ${total} 道菜）` }}
          </button>
        </div>
      </PageState>

      <el-dialog v-model="dialog" :title="dialogTitle" width="min(560px, 92vw)" :close-on-click-modal="false">
        <el-form class="mp-form" label-position="top" @submit.prevent="submit">
          <el-form-item label="菜名">
            <el-input v-model="form.title" maxlength="64" show-word-limit
                      placeholder="例如：招牌牛肉面" />
          </el-form-item>

          <el-form-item label="描述">
            <el-input v-model="form.description" type="textarea" :rows="3" maxlength="255"
                      show-word-limit placeholder="一句话介绍这道菜（选填）" />
          </el-form-item>

          <div class="mp-form-grid">
            <el-form-item label="原价（元）">
              <el-input-number v-model="form.originalPrice" :min="0.01" :max="99999999.99"
                               :precision="2" :step="1" controls-position="right"
                               style="width:100%" />
            </el-form-item>
            <el-form-item label="售价（元）">
              <el-input-number v-model="form.salePrice" :min="0.01" :max="99999999.99"
                               :precision="2" :step="1" controls-position="right"
                               style="width:100%" />
            </el-form-item>
            <el-form-item label="库存（份）">
              <el-input-number v-model="form.stock" :min="0" :max="999999"
                               :precision="0" :step="10" controls-position="right"
                               style="width:100%" />
            </el-form-item>
            <el-form-item v-if="!editingId" label="创建后状态">
              <el-radio-group v-model="form.status">
                <el-radio :value="1">上架</el-radio>
                <el-radio :value="0">下架</el-radio>
              </el-radio-group>
            </el-form-item>
          </div>

          <p class="mp-tip">售价不能高于原价；库存为 0 时顾客看到「售罄」。编辑时上下架请用列表里的操作按钮。</p>
        </el-form>

        <template #footer>
          <button class="btn-ghost" style="margin-right:10px" @click="dialog = false">取消</button>
          <button class="btn-gold" :disabled="submitting" @click="submit">
            {{ submitting ? '保存中…' : '保存' }}
          </button>
        </template>
      </el-dialog>
    </template>
  </MerchantShell>
</template>

<style scoped>
.mp-head { padding: 10px 0 26px; }
.mp-title {
  margin: 14px 0 0;
  font-size: clamp(27px, 4vw, 38px);
  line-height: 1.2;
  letter-spacing: .04em;
}
.mp-sub { margin: 12px 0 0; max-width: 640px; font-size: 13px; line-height: 1.9; color: var(--text-2); }
.mp-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-top: 26px;
  flex-wrap: wrap;
}
.mp-tabs { display: flex; gap: 10px; }
.mp-create { padding: 10px 22px; }

.mp-table-wrap {
  overflow-x: auto;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: linear-gradient(180deg, var(--ink-3), var(--ink-2));
}
.mp-table { width: 100%; min-width: 820px; border-collapse: collapse; }
.mp-table th {
  padding: 13px 16px;
  text-align: left;
  font-size: 10.5px;
  font-weight: 500;
  letter-spacing: .16em;
  color: var(--text-3);
  border-bottom: 1px solid var(--line);
  white-space: nowrap;
}
.mp-table td {
  padding: 16px;
  vertical-align: middle;
  border-bottom: 1px solid rgba(255, 255, 255, .05);
  font-size: 13px;
}
.mp-table tr:last-child td { border-bottom: none; }
.mp-table tbody tr:hover { background: rgba(255, 255, 255, .018); }

.mp-name { margin-bottom: 7px; font-size: 14px; line-height: 1.5; }
.mp-desc {
  max-width: 300px;
  margin-top: -2px;
  font-size: 11.5px;
  line-height: 1.7;
  color: var(--text-3);
  overflow-wrap: anywhere;
}
.mp-price { font-family: var(--font-serif); font-size: 19px; color: var(--gold-4); }
.mp-dim { margin-top: 5px; font-size: 11px; line-height: 1.6; color: var(--text-3); }
.mp-original { text-decoration: line-through; }
.mp-low { color: var(--danger); }
.mp-ops { display: inline-flex; gap: 8px; justify-content: flex-end; }
.mp-more { text-align: center; margin-top: 24px; }

.mp-form { margin-top: 4px; }
.mp-form-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 0 16px; }
.mp-tip { margin: 0; font-size: 11.5px; line-height: 1.8; color: var(--text-3); }

@media (max-width: 620px) {
  .mp-form-grid { grid-template-columns: 1fr; }
  .mp-actions { align-items: stretch; }
  .mp-create { width: 100%; }
}
</style>
