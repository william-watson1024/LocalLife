<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import PageState from '../components/PageState.vue'
import MerchantShell from '../components/MerchantShell.vue'
import MerchantLogin from '../components/MerchantLogin.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)
const currentId = computed(() => Number(merchantAuth.staff?.staffId))

const loading = ref(false)
const rows = ref([])

async function loadStaff() {
  loading.value = true
  try {
    rows.value = (await merchantApi.staffList()) || []
  } catch { /* 请求层已提示 */ } finally {
    loading.value = false
  }
}

/* ---------------- 新增 ---------------- */

const createVisible = ref(false)
const creating = ref(false)
const createForm = ref(newCreateForm())

function newCreateForm() {
  return { name: '', phone: '', password: '', role: 2 }
}

function openCreate() {
  createForm.value = newCreateForm()
  createVisible.value = true
}

function validateCreate() {
  const f = createForm.value
  const name = String(f.name || '').trim()
  if (!name) return '请输入姓名'
  if (name.length > 32) return '姓名最多 32 个字符'
  if (!/^1[3-9]\d{9}$/.test(String(f.phone || '').trim())) return '请输入 11 位手机号'
  if (!f.password || f.password.length < 6 || f.password.length > 32) return '密码长度为 6-32 位'
  if (f.role !== 1 && f.role !== 2) return '请选择角色'
  return ''
}

async function submitCreate() {
  if (creating.value) return
  const error = validateCreate()
  if (error) return ElMessage.warning(error)

  creating.value = true
  try {
    await merchantApi.createStaff({
      phone: createForm.value.phone.trim(),
      name: createForm.value.name.trim(),
      password: createForm.value.password,
      role: Number(createForm.value.role)
    })
    ElMessage.success('店员已添加')
    createVisible.value = false
    await loadStaff()
  } catch { /* 已提示 */ } finally {
    creating.value = false
  }
}

/* ---------------- 改角色 / 状态 ---------------- */

async function toggleRole(row) {
  const next = row.role === 1 ? 2 : 1
  const label = next === 1 ? '店长' : '店员'
  const tip = next === 1
    ? `设为店长后，「${row.name}」将拥有本店全部管理权限（门店资料、菜品/券编辑、发券、店员管理）。确认？`
    : `设为店员后，「${row.name}」将不能管理门店资料、编辑菜品、发券或管理店员。确认？`
  try {
    await ElMessageBox.confirm(tip, `设为${label}`, {
      confirmButtonText: '确认',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  try {
    await merchantApi.updateStaff(row.id, { role: next })
    ElMessage.success(`已设为${label}`)
    await loadStaff()
  } catch { /* 已提示 */ }
}

async function toggleStatus(row) {
  const next = row.status === 0 ? 1 : 0
  const action = next === 1 ? '禁用' : '启用'
  if (next === 1) {
    try {
      await ElMessageBox.confirm(
        `禁用后「${row.name}」将不能登录商户端，已登录的会话也会在下一次请求时失效。确认禁用？`,
        '禁用账号',
        { confirmButtonText: '禁用', cancelButtonText: '取消', type: 'warning' }
      )
    } catch {
      return
    }
  }
  try {
    await merchantApi.updateStaff(row.id, { status: next })
    ElMessage.success(`已${action}`)
    await loadStaff()
  } catch { /* 已提示 */ }
}

/* ---------------- 重置密码 ---------------- */

const resetVisible = ref(false)
const resetting = ref(false)
const resetTarget = ref(null)
const resetForm = ref({ newPassword: '', confirmPassword: '' })

function openReset(row) {
  resetTarget.value = row
  resetForm.value = { newPassword: '', confirmPassword: '' }
  resetVisible.value = true
}

async function submitReset() {
  if (resetting.value || !resetTarget.value) return
  const f = resetForm.value
  if (!f.newPassword || f.newPassword.length < 6 || f.newPassword.length > 32) {
    return ElMessage.warning('密码长度为 6-32 位')
  }
  if (f.newPassword !== f.confirmPassword) {
    return ElMessage.warning('两次输入的新密码不一致')
  }

  resetting.value = true
  try {
    await merchantApi.resetStaffPassword(resetTarget.value.id, { newPassword: f.newPassword })
    ElMessage.success('密码已重置，请通知本人使用新密码登录')
    resetVisible.value = false
  } catch { /* 已提示 */ } finally {
    resetting.value = false
  }
}

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')

onMounted(() => {
  if (loggedIn.value) loadStaff()
})
</script>

<template>
  <MerchantShell wide>
    <MerchantLogin v-if="!loggedIn" @success="loadStaff" />

    <template v-else>
      <section class="ms-head">
        <p class="eyebrow">门店团队</p>
        <h1 class="ms-title">店员管理</h1>
        <p class="ms-sub">
          店长拥有本店全部权限；店员只能核销、查看经营数据/菜品/券、上下架菜品（售罄）和修改自己的密码。
          手机号是登录账号，全平台唯一。
        </p>

        <div class="ms-actions">
          <span class="ms-count">共 {{ rows.length }} 个账号</span>
          <button class="btn-primary ms-create" @click="openCreate">新增店员</button>
        </div>
      </section>

      <PageState :loading="loading" :empty="!rows.length" empty-text="还没有店员，新增一个开始">
        <div class="panel ms-table-wrap">
          <table class="ms-table">
            <thead>
              <tr>
                <th>姓名</th>
                <th>手机号</th>
                <th>角色</th>
                <th>状态</th>
                <th>创建时间</th>
                <th class="act">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in rows" :key="row.id">
                <td>
                  <span class="ms-name">{{ row.name }}</span>
                  <span v-if="row.id === currentId" class="ms-self">我</span>
                </td>
                <td class="ms-phone">{{ row.phone }}</td>
                <td>
                  <span class="status-pill" :class="row.role === 1 ? 'status-20' : 'status-70'">
                    {{ row.role === 1 ? '店长' : '店员' }}
                  </span>
                </td>
                <td>
                  <span class="status-pill" :class="row.status === 0 ? 'status-10' : 'status-80'">
                    {{ row.status === 0 ? '正常' : '已禁用' }}
                  </span>
                </td>
                <td class="ms-time">{{ fmt(row.createdAt) }}</td>
                <td class="act">
                  <div class="ms-ops">
                    <template v-if="row.id !== currentId">
                      <button class="btn-ghost btn-sm" @click="toggleRole(row)">
                        {{ row.role === 1 ? '设为店员' : '设为店长' }}
                      </button>
                      <button class="btn-ghost btn-sm" @click="toggleStatus(row)">
                        {{ row.status === 0 ? '禁用' : '启用' }}
                      </button>
                    </template>
                    <button class="btn-ghost btn-sm" @click="openReset(row)">重置密码</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </PageState>

      <el-dialog v-model="createVisible" title="新增店员" width="min(460px, 92vw)" class="ms-dialog" :close-on-click-modal="false">
        <el-form class="ms-form" label-position="top" @submit.prevent="submitCreate">
          <el-form-item label="姓名">
            <el-input v-model="createForm.name" maxlength="32" show-word-limit
                      placeholder="例如：小王" />
          </el-form-item>
          <el-form-item label="手机号">
            <el-input v-model="createForm.phone" maxlength="11"
                      placeholder="11 位手机号，作为登录账号" />
          </el-form-item>
          <el-form-item label="初始密码">
            <el-input v-model="createForm.password" type="password" show-password maxlength="32"
                      placeholder="6-32 位字符" autocomplete="new-password" />
          </el-form-item>
          <el-form-item label="角色">
            <el-radio-group v-model="createForm.role">
              <el-radio :value="2">店员</el-radio>
              <el-radio :value="1">店长</el-radio>
            </el-radio-group>
          </el-form-item>
        </el-form>

        <p class="ms-tip">新账号创建后即可登录；请通过线下安全方式告知本人初始密码，登录后可在顶部「修改密码」里自助更换。</p>

        <template #footer>
          <button class="btn-ghost" style="margin-right:10px" @click="createVisible = false">取消</button>
          <button class="btn-primary" :disabled="creating" @click="submitCreate">
            {{ creating ? '创建中…' : '创建' }}
          </button>
        </template>
      </el-dialog>

      <el-dialog v-model="resetVisible" title="重置密码" width="min(420px, 92vw)" class="ms-dialog" :close-on-click-modal="false">
        <p class="ms-reset-target">为「{{ resetTarget?.name }}」设置新密码</p>
        <el-form class="ms-form" label-position="top" @submit.prevent="submitReset">
          <el-form-item label="新密码">
            <el-input v-model="resetForm.newPassword" type="password" show-password maxlength="32"
                      placeholder="6-32 位字符" autocomplete="new-password" />
          </el-form-item>
          <el-form-item label="确认新密码">
            <el-input v-model="resetForm.confirmPassword" type="password" show-password maxlength="32"
                      placeholder="再次输入新密码" autocomplete="new-password" />
          </el-form-item>
        </el-form>
        <p class="ms-tip">重置后旧密码立即失效，已登录的会话不会马上被踢下线，下次登录必须使用新密码。</p>

        <template #footer>
          <button class="btn-ghost" style="margin-right:10px" @click="resetVisible = false">取消</button>
          <button class="btn-primary" :disabled="resetting" @click="submitReset">
            {{ resetting ? '提交中…' : '确认重置' }}
          </button>
        </template>
      </el-dialog>
    </template>
  </MerchantShell>
</template>

<style scoped>
.ms-head { padding-top: 8px; }
.ms-title {
  margin: 16px 0 0;
  font-size: clamp(30px, 4.4vw, 44px);
  line-height: 1.12;
  letter-spacing: 0;
}
.ms-sub { margin: 12px 0 0; max-width: 680px; font-size: 14px; line-height: 1.8; color: var(--text-2); }
.ms-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin: 28px 0 24px;
  flex-wrap: wrap;
}
.ms-count { font-size: 13px; color: var(--text-3); }
.ms-create { padding: 11px 22px; }

.ms-table-wrap {
  overflow-x: auto;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.ms-table { width: 100%; min-width: 780px; border-collapse: collapse; }
.ms-table th {
  padding: 12px 16px;
  text-align: left;
  background: var(--ink-3);
  border-bottom: 1px solid var(--ink);
  border-right: 1px solid var(--line);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .06em;
  color: var(--ink);
  white-space: nowrap;
}
.ms-table th:last-child { border-right: 0; }
.ms-table td {
  padding: 16px;
  vertical-align: middle;
  border-bottom: 1px solid var(--line);
  border-right: 1px solid var(--line);
  font-size: 14px;
}
.ms-table td:last-child { border-right: 0; }
.ms-table tbody tr:last-child td { border-bottom: 0; }
.ms-table tbody tr:hover { background: rgba(217, 255, 74, .22); }
.ms-table th.act { text-align: right; }
.ms-table .act { text-align: right; }

.ms-name { font-size: 15px; font-weight: 600; }
/* 「我」做成荧光绿小贴纸，方角，不再用胶囊 */
.ms-self {
  display: inline-block;
  margin-left: 8px;
  padding: 1px 7px;
  border: 1.5px solid var(--ink);
  font-size: 12px;
  font-weight: 700;
  line-height: 1.5;
  color: var(--ink);
  background: var(--lime);
}
.ms-phone { font-variant-numeric: tabular-nums; color: var(--text-2); }
.ms-time { font-size: 13px; color: var(--text-3); white-space: nowrap; font-variant-numeric: tabular-nums; }
.ms-ops { display: inline-flex; gap: 8px; justify-content: flex-end; }
.ms-ops .btn-sm { white-space: nowrap; }

.ms-form { margin-top: 4px; }
.ms-tip { margin: 0; font-size: 13px; line-height: 1.8; color: var(--text-3); }
.ms-reset-target { margin: 0 0 16px; font-size: 14px; line-height: 1.7; color: var(--text-2); }

@media (max-width: 620px) {
  .ms-actions { align-items: stretch; }
  .ms-create { width: 100%; }
}
</style>

<style>
/* el-dialog 被 teleport 到 body，scoped 样式够不到；用专属类名去掉 Element 的柔光投影 */
.ms-dialog { box-shadow: none !important; }
</style>
