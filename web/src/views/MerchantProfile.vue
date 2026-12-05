<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)
const loading = ref(true)
const saving = ref(false)
const toggling = ref(false)
const merchant = ref(null)
const form = ref(newForm())

function newForm() {
  return {
    name: '',
    category: '',
    address: '',
    phone: '',
    businessHours: '',
    tags: '',
    avgPrice: 0,
    hasPrivateRoom: 0,
    metroDistanceM: 0,
    spicyLevel: 0
  }
}

function fillForm(m) {
  form.value = {
    name: m.name || '',
    category: m.category || '',
    address: m.address || '',
    phone: m.phone || '',
    businessHours: m.businessHours || '',
    tags: m.tags || '',
    avgPrice: Number(m.avgPrice || 0),
    hasPrivateRoom: Number(m.hasPrivateRoom) === 1 ? 1 : 0,
    metroDistanceM: Number(m.metroDistanceM || 0),
    spicyLevel: Number(m.spicyLevel || 0)
  }
}

const openStatus = computed(() => Number(merchant.value?.openStatus ?? 0))
const openStatusText = computed(() => ['待开业', '营业中', '停业'][openStatus.value] || '待开业')
const openStatusClass = computed(() => ['status-10', 'status-20', 'status-80'][openStatus.value] || 'status-10')
const openStatusHint = computed(() => {
  if (openStatus.value === 1) return 'C 端已展示本店和已上架菜品。'
  if (openStatus.value === 2) return 'C 端已隐藏本店和全部菜品，重新开业后恢复展示。'
  return '店铺尚未对顾客展示，完善资料后点击开业。'
})

async function loadProfile() {
  loading.value = true
  try {
    const m = await merchantApi.profile()
    merchant.value = m
    fillForm(m)
  } finally {
    loading.value = false
  }
}

// 和后端 @Digits/范围校验保持一致；前端先挡一轮，避免白跑接口
function isMoney(value) {
  const n = Number(value)
  return Number.isFinite(n) && n >= 0 && n <= 999999.99 && /^\d+(\.\d{1,2})?$/.test(String(n))
}

function isIntInRange(value, min, max) {
  if (value === null || value === undefined || value === '') return false
  const n = Number(value)
  return Number.isInteger(n) && n >= min && n <= max
}

function validate() {
  const f = form.value
  const name = String(f.name || '').trim()
  if (name.length < 2 || name.length > 64) return '店铺名称为 2-64 个字符'
  if (!String(f.category || '').trim()) return '请输入品类'
  if (String(f.category).trim().length > 32) return '品类最多 32 个字符'
  if (!String(f.address || '').trim()) return '请输入店铺地址'
  if (String(f.address).trim().length > 255) return '地址最多 255 个字符'
  if (String(f.phone || '').trim().length > 20) return '联系电话最多 20 个字符'
  if (String(f.businessHours || '').trim().length > 32) return '营业时间最多 32 个字符'
  if (String(f.tags || '').trim().length > 128) return '标签最多 128 个字符'
  if (!isMoney(f.avgPrice)) return '人均价格必须是 0-999999.99，最多两位小数'
  if (!isIntInRange(f.metroDistanceM, 0, 999999)) return '距地铁距离必须是 0-999999 的整数'
  if (Number(f.hasPrivateRoom) !== 0 && Number(f.hasPrivateRoom) !== 1) return '包间标记不正确'
  if (!isIntInRange(f.spicyLevel, 0, 3)) return '辣度必须是 0-3'
  return ''
}

async function save() {
  if (saving.value) return
  const error = validate()
  if (error) return ElMessage.warning(error)

  const f = form.value
  saving.value = true
  try {
    const m = await merchantApi.profileUpdate({
      name: f.name.trim(),
      category: f.category.trim(),
      address: f.address.trim(),
      phone: String(f.phone || '').trim(),
      businessHours: String(f.businessHours || '').trim(),
      tags: String(f.tags || '').trim(),
      avgPrice: Number(f.avgPrice),
      hasPrivateRoom: Number(f.hasPrivateRoom),
      metroDistanceM: Number(f.metroDistanceM),
      spicyLevel: Number(f.spicyLevel)
    })
    merchant.value = m
    fillForm(m)
    // 顶部导航显示的是登录时缓存的店名，改名后同步一下
    if (merchantAuth.staff) merchantAuth.staff.merchantName = m.name
    ElMessage.success('门店资料已保存')
  } catch { /* 已提示 */ } finally {
    saving.value = false
  }
}

async function setOpenStatus(target) {
  if (toggling.value) return
  if (target === 2) {
    try {
      await ElMessageBox.confirm(
        '停业后 C 端会立即隐藏本店和本店全部菜品，已产生的订单和已领取的券不受影响。确认停业？',
        '确认停业',
        { confirmButtonText: '停业', cancelButtonText: '取消', type: 'warning' }
      )
    } catch {
      return
    }
  }

  toggling.value = true
  try {
    const m = await merchantApi.openStatus(target)
    // 只刷新状态卡：表单里可能还有没保存的编辑，不能因为切状态把它们冲掉
    merchant.value = m
    if (merchantAuth.staff) merchantAuth.staff.merchantName = m.name
    ElMessage.success(target === 1 ? '已开业，C 端已展示本店' : '已停业，C 端已隐藏本店')
  } catch { /* 已提示 */ } finally {
    toggling.value = false
  }
}

onMounted(() => {
  if (loggedIn.value) loadProfile()
})
</script>

<template>
  <MerchantShell wide>
    <MerchantLogin v-if="!loggedIn" @success="loadProfile" />

    <template v-else>
      <section class="pf-head">
        <p class="eyebrow">Store Profile</p>
        <h1 class="pf-title">门店资料</h1>
        <p class="pf-sub">
          这里维护的信息会展示在 C 端商家列表和详情页。待开业和停业店铺仍可登录，
          但只有「营业中」的店和它的菜品会对顾客可见。
        </p>
      </section>

      <PageState :loading="loading" :empty="!merchant" empty-text="门店资料加载失败，请刷新重试">
        <section class="panel pf-status">
          <div class="pf-status-left">
            <span class="status-pill" :class="openStatusClass">{{ openStatusText }}</span>
            <div>
              <div class="pf-status-name">{{ merchant.name }}</div>
              <div class="pf-status-hint">{{ openStatusHint }}</div>
            </div>
          </div>

          <button v-if="openStatus === 0" class="btn-gold pf-status-btn" :disabled="toggling"
                  @click="setOpenStatus(1)">
            {{ toggling ? '处理中…' : '开 业' }}
          </button>
          <button v-else-if="openStatus === 1" class="btn-ghost pf-status-btn" :disabled="toggling"
                  @click="setOpenStatus(2)">
            {{ toggling ? '处理中…' : '停 业' }}
          </button>
          <button v-else class="btn-gold pf-status-btn" :disabled="toggling"
                  @click="setOpenStatus(1)">
            {{ toggling ? '处理中…' : '重新开业' }}
          </button>
        </section>

        <div v-if="openStatus === 0" class="pf-notice">
          <span class="pf-notice-icon">!</span>
          <div>
            <strong>待开业</strong>
            <p>完善资料后点击开业，C 端才会展示。</p>
          </div>
        </div>

        <section class="panel pf-panel">
          <el-form label-position="top" @submit.prevent="save">
            <div class="pf-grid">
              <el-form-item label="店铺名称">
                <el-input v-model="form.name" maxlength="64" show-word-limit
                          placeholder="例如：蜀九香火锅 · 国贸店" />
              </el-form-item>

              <el-form-item label="品类">
                <el-input v-model="form.category" maxlength="32" show-word-limit
                          placeholder="例如：火锅 / 咖啡 / 江浙菜" />
              </el-form-item>

              <el-form-item label="店铺地址" class="pf-span-2">
                <el-input v-model="form.address" maxlength="255" show-word-limit
                          placeholder="例如：朝阳区建国路 88 号 SKP 对面" />
              </el-form-item>

              <el-form-item label="联系电话">
                <el-input v-model="form.phone" maxlength="20" show-word-limit
                          placeholder="选填，顾客可在详情页看到" />
              </el-form-item>

              <el-form-item label="营业时间">
                <el-input v-model="form.businessHours" maxlength="32" show-word-limit
                          placeholder="例如：11:00-22:00" />
              </el-form-item>

              <el-form-item label="标签" class="pf-span-2">
                <el-input v-model="form.tags" maxlength="128" show-word-limit
                          placeholder="用逗号分隔，例如：包间,约会,地铁" />
              </el-form-item>

              <el-form-item label="人均价格（元）">
                <el-input-number v-model="form.avgPrice" :min="0" :max="999999.99"
                                 :precision="2" :step="10" controls-position="right"
                                 style="width:100%" />
              </el-form-item>

              <el-form-item label="距地铁（米）">
                <el-input-number v-model="form.metroDistanceM" :min="0" :max="999999"
                                 :precision="0" :step="50" controls-position="right"
                                 style="width:100%" />
              </el-form-item>

              <el-form-item label="是否有包间">
                <el-radio-group v-model="form.hasPrivateRoom">
                  <el-radio :value="0">无包间</el-radio>
                  <el-radio :value="1">有包间</el-radio>
                </el-radio-group>
              </el-form-item>

              <el-form-item label="辣度">
                <el-select v-model="form.spicyLevel" style="width:100%">
                  <el-option :value="0" label="不辣" />
                  <el-option :value="1" label="微辣 1/3" />
                  <el-option :value="2" label="中辣 2/3" />
                  <el-option :value="3" label="重辣 3/3" />
                </el-select>
              </el-form-item>
            </div>

            <p class="pf-tip">评分由用户评价产生，不能在商户端修改；平台账号状态由平台管理。</p>

            <div class="pf-actions">
              <button class="btn-gold pf-save" type="submit" :disabled="saving">
                {{ saving ? '保存中…' : '保存资料' }}
              </button>
            </div>
          </el-form>
        </section>
      </PageState>
    </template>
  </MerchantShell>
</template>

<style scoped>
.pf-head { padding: 10px 0 26px; }
.pf-title {
  margin: 14px 0 0;
  font-size: clamp(27px, 4vw, 38px);
  line-height: 1.2;
  letter-spacing: .04em;
}
.pf-sub { margin: 12px 0 0; max-width: 680px; font-size: 13px; line-height: 1.9; color: var(--text-2); }

.pf-status {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding: 20px 24px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}
.pf-status-left { display: flex; align-items: center; gap: 16px; min-width: 0; }
.pf-status-name {
  font-family: var(--font-serif);
  font-size: 18px;
  letter-spacing: .03em;
  line-height: 1.4;
  overflow-wrap: anywhere;
}
.pf-status-hint { margin-top: 5px; font-size: 11.5px; line-height: 1.7; color: var(--text-3); }
.pf-status-btn { padding: 10px 26px; }

.pf-notice {
  display: flex;
  align-items: flex-start;
  gap: 14px;
  padding: 18px 22px;
  margin-bottom: 16px;
  border: 1px solid rgba(217, 182, 78, .42);
  border-radius: var(--r-md);
  background: linear-gradient(120deg, rgba(201, 162, 39, .14), rgba(201, 162, 39, .03));
}
.pf-notice-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 24px;
  width: 24px;
  height: 24px;
  margin-top: 1px;
  border-radius: 50%;
  font-size: 14px;
  font-weight: 600;
  color: #241c05;
  background: linear-gradient(135deg, var(--gold-2), var(--gold-4));
}
.pf-notice strong { font-size: 13.5px; color: var(--gold-4); letter-spacing: .06em; }
.pf-notice p { margin: 5px 0 0; font-size: 12.5px; line-height: 1.8; color: var(--text-2); }

.pf-panel { padding: 26px 26px 22px; }
.pf-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 0 18px; }
.pf-span-2 { grid-column: 1 / -1; }
.pf-tip { margin: 2px 0 0; font-size: 11.5px; line-height: 1.8; color: var(--text-3); }
.pf-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 22px;
  padding-top: 20px;
  border-top: 1px solid rgba(255, 255, 255, .06);
}
.pf-save { padding: 11px 30px; }

@media (max-width: 640px) {
  .pf-grid { grid-template-columns: 1fr; }
  .pf-span-2 { grid-column: auto; }
  .pf-panel { padding: 20px 16px 18px; }
  .pf-status { align-items: stretch; }
  .pf-status-btn { width: 100%; }
}
</style>
