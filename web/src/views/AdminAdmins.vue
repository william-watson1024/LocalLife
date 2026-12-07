<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { adminApi } from '../api'
import { adminAuth, ADMIN_ROLE, ADMIN_ROLE_TEXT } from '../store/adminAuth'
import PageState from '../components/PageState.vue'

const ROLE_OPTIONS = [
  { value: ADMIN_ROLE.SUPER, label: ADMIN_ROLE_TEXT[ADMIN_ROLE.SUPER] },
  { value: ADMIN_ROLE.OPERATOR, label: ADMIN_ROLE_TEXT[ADMIN_ROLE.OPERATOR] },
  { value: ADMIN_ROLE.FINANCE, label: ADMIN_ROLE_TEXT[ADMIN_ROLE.FINANCE] }
]

const ROLE_CLASS = {
  [ADMIN_ROLE.SUPER]: 'is-super',
  [ADMIN_ROLE.OPERATOR]: 'is-operator',
  [ADMIN_ROLE.FINANCE]: 'is-finance'
}

const list = ref([])
const total = ref(0)
const page = ref(1)
const size = ref(20)
const loading = ref(true)
const error = ref('')
const updatingId = ref(null)
let loadSeq = 0

/**
 * 契约只约定 status 字段，没有固定 0/1 哪边是启用。
 * 当前登录的管理员一定是启用状态，所以用 /me 的 status 校准：
 * me.status 是 0 → 0 正常；是 1 → 1 正常。校准失败时退回项目 user 表口径（0 正常）。
 */
const normalStatus = ref(0)
const disabledStatus = computed(() => (normalStatus.value === 0 ? 1 : 0))
async function calibrateStatus() {
  try {
    const me = await adminApi.me()
    const status = Number(me?.status)
    if (status === 0 || status === 1) normalStatus.value = status
  } catch {
    // 401 已由请求层跳登录；其它错误保留默认口径即可
  }
}

// 列表行来自 AdminAccountService.AdminRow，主键字段是 adminId（没有 id）
const selfId = computed(() => adminAuth.admin?.adminId)
const isSelf = (row) => row?.adminId != null && selfId.value != null
  && String(row.adminId) === String(selfId.value)
const isEnabled = (row) => Number(row.status) === normalStatus.value
const roleText = (role) => ADMIN_ROLE_TEXT[Number(role)] || '—'
const roleClass = (role) => ROLE_CLASS[Number(role)] || ''
const displayName = (row) => row?.name || row?.username || '—'

function statusText(row) {
  if (row?.status === undefined || row?.status === null) return '—'
  return isEnabled(row) ? '正常' : '禁用'
}

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await adminApi.admins({ page: page.value, size: size.value })
    if (seq !== loadSeq) return
    list.value = Array.isArray(res?.records) ? res.records : []
    total.value = Number(res?.total || 0)
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '管理员列表加载失败')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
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

async function reloadAfterChange() {
  if (list.value.length === 1 && page.value > 1) page.value -= 1
  await load()
}

/* ---------- 新增 ---------- */
const createVisible = ref(false)
const creating = ref(false)
const createError = ref('')
const createForm = reactive({ username: '', password: '', name: '', role: ADMIN_ROLE.OPERATOR })

function openCreate() {
  createForm.username = ''
  createForm.password = ''
  createForm.name = ''
  createForm.role = ADMIN_ROLE.OPERATOR
  createError.value = ''
  createVisible.value = true
}

function validateCreate() {
  if (!createForm.username.trim()) return '请输入用户名'
  if (!createForm.password) return '请输入初始密码'
  if (createForm.password.length < 6 || createForm.password.length > 32) return '密码长度为 6–32 位'
  if (!createForm.name.trim()) return '请输入姓名'
  if (![1, 2, 3].includes(Number(createForm.role))) return '请选择角色'
  return ''
}

async function submitCreate() {
  if (creating.value) return
  const message = validateCreate()
  if (message) {
    createError.value = message
    return
  }
  creating.value = true
  createError.value = ''
  try {
    await adminApi.createAdmin({
      username: createForm.username.trim(),
      password: createForm.password,
      name: createForm.name.trim(),
      role: Number(createForm.role)
    })
    ElMessage.success('管理员已创建')
    createVisible.value = false
    page.value = 1
    await load()
  } catch (e) {
    createError.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '创建失败，请稍后重试')
  } finally {
    creating.value = false
  }
}

/* ---------- 编辑姓名 / 角色 ---------- */
const editVisible = ref(false)
const editing = ref(null)
const savingEdit = ref(false)
const editError = ref('')
const editForm = reactive({ name: '', role: ADMIN_ROLE.OPERATOR })

const editingSelf = computed(() => isSelf(editing.value))

function openEdit(row) {
  if (!row?.adminId) return
  editing.value = row
  editForm.name = row.name || ''
  editForm.role = Number(row.role) || ADMIN_ROLE.OPERATOR
  editError.value = ''
  editVisible.value = true
}

async function submitEdit() {
  if (!editing.value?.adminId || savingEdit.value) return
  if (!editForm.name.trim()) {
    editError.value = '请输入姓名'
    return
  }
  if (![1, 2, 3].includes(Number(editForm.role))) {
    editError.value = '请选择角色'
    return
  }
  const payload = { name: editForm.name.trim() }
  // 自己的角色不允许在这里改；不发 role 字段，避免后端把「未变更」也当成越权操作
  if (!editingSelf.value) payload.role = Number(editForm.role)

  savingEdit.value = true
  editError.value = ''
  try {
    await adminApi.updateAdmin(editing.value.adminId, payload)
    // 改的是自己的姓名时同步顶栏缓存（角色/状态本来就不允许在这里改）
    if (editingSelf.value) adminAuth.updateAdmin({ name: payload.name })
    ElMessage.success('管理员信息已更新')
    editVisible.value = false
    await load()
  } catch (e) {
    editError.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '保存失败，请稍后重试')
  } finally {
    savingEdit.value = false
  }
}

/* ---------- 启用 / 禁用 ---------- */
async function toggleStatus(row) {
  if (!row?.adminId) return
  if (isSelf(row)) {
    ElMessage.warning('不能操作当前登录账号的状态')
    return
  }
  const target = isEnabled(row) ? disabledStatus.value : normalStatus.value
  const action = target === normalStatus.value ? '启用' : '禁用'
  try {
    await ElMessageBox.confirm(
      action === '禁用'
        ? `禁用后「${displayName(row)}」将无法登录管理端，已登录的会话也会在后续请求被拒绝。确定禁用？`
        : `启用后「${displayName(row)}」可以重新登录管理端。确定启用？`,
      action + '管理员账号',
      { confirmButtonText: '确定' + action, cancelButtonText: '再想想', type: 'warning' }
    )
  } catch { return }

  if (updatingId.value !== null) return
  updatingId.value = row.adminId
  try {
    await adminApi.updateAdmin(row.adminId, { status: target })
    ElMessage.success('已' + action)
    await reloadAfterChange()
  } catch {
    // 可能已被其他超级管理员改动：刷新回真实状态
    await reloadAfterChange()
  } finally {
    updatingId.value = null
  }
}

/* ---------- 重置密码 ---------- */
const resetVisible = ref(false)
const resetTarget = ref(null)
const resetting = ref(false)
const resetError = ref('')
const resetForm = reactive({ newPassword: '', confirmPassword: '' })

function openReset(row) {
  if (!row?.adminId) return
  resetTarget.value = row
  resetForm.newPassword = ''
  resetForm.confirmPassword = ''
  resetError.value = ''
  resetVisible.value = true
}

async function submitReset() {
  if (!resetTarget.value?.adminId || resetting.value) return
  if (!resetForm.newPassword) {
    resetError.value = '请输入新密码'
    return
  }
  if (resetForm.newPassword.length < 6 || resetForm.newPassword.length > 32) {
    resetError.value = '密码长度为 6–32 位'
    return
  }
  if (resetForm.newPassword !== resetForm.confirmPassword) {
    resetError.value = '两次输入的新密码不一致'
    return
  }

  resetting.value = true
  resetError.value = ''
  try {
    await adminApi.resetAdminPassword(resetTarget.value.adminId, {
      newPassword: resetForm.newPassword
    })
    ElMessage.success('密码已重置')
    resetVisible.value = false
  } catch (e) {
    resetError.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '重置失败，请稍后重试')
  } finally {
    resetting.value = false
  }
}

// 窄屏把 5 列压成一条账号卡：账号 / 姓名·角色 / 状态 / 操作
const narrow = ref(false)
let narrowQuery = null
function syncNarrow(event) {
  narrow.value = event.matches
}

onMounted(() => {
  if (typeof window !== 'undefined' && window.matchMedia) {
    narrowQuery = window.matchMedia('(max-width: 820px)')
    narrow.value = narrowQuery.matches
    narrowQuery.addEventListener('change', syncNarrow)
  }
  calibrateStatus()
  load()
})

onBeforeUnmount(() => {
  narrowQuery?.removeEventListener('change', syncNarrow)
})
</script>

<template>
  <div class="page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-title">管理员<span class="accent-text">账号</span></h1>
      </div>
      <button class="btn-primary page-head-action" @click="openCreate">新增管理员</button>
    </header>

    <p v-if="error && list.length" class="error-bar">
      <span>{{ error }}（列表为上一次结果）</span>
      <button class="btn-text" @click="load">重试</button>
    </p>

    <div v-if="error && !list.length && !loading" class="admins-error panel">
      <p class="admins-error-title">管理员列表加载失败</p>
      <p class="admins-error-text">{{ error }}</p>
      <button class="btn-primary" :disabled="loading" @click="load">重试</button>
    </div>

    <PageState v-else :loading="loading" :empty="!list.length" empty-text="还没有管理员账号">
      <div v-if="narrow" class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="账号" min-width="0">
            <template #default="{ row }">
              <div class="account-card">
                <div class="account-card-head">
                  <span class="account-card-name">{{ row.username || '—' }}</span>
                  <span class="status-pill" :class="isEnabled(row) ? 'is-on' : 'is-off'">
                    {{ statusText(row) }}
                  </span>
                </div>
                <div class="account-card-meta dim">
                  <span class="account-card-id">#{{ row.adminId }}</span>
                  <span>{{ row.name || '—' }}</span>
                  <span class="role-tag" :class="roleClass(row.role)">{{ roleText(row.role) }}</span>
                  <span v-if="isSelf(row)" class="self-tag">当前账号</span>
                </div>
                <div class="account-card-actions">
                  <button class="btn-ghost btn-sm" @click="openEdit(row)">编辑</button>
                  <button class="btn-ghost btn-sm"
                          :class="{ 'is-danger': isEnabled(row) }"
                          :disabled="isSelf(row) || updatingId !== null"
                          @click="toggleStatus(row)">
                    {{ isEnabled(row) ? '禁用' : '启用' }}
                  </button>
                  <button class="btn-ghost btn-sm" @click="openReset(row)">重置密码</button>
                </div>
              </div>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-else class="table-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column label="用户名" min-width="220">
            <template #default="{ row }">
              <span class="account-id">#{{ row.adminId }}</span>
              <span class="mono">{{ row.username || '—' }}</span>
              <span v-if="isSelf(row)" class="self-tag">当前账号</span>
            </template>
          </el-table-column>

          <el-table-column label="姓名" min-width="120">
            <template #default="{ row }">{{ row.name || '—' }}</template>
          </el-table-column>

          <el-table-column label="角色" width="130">
            <template #default="{ row }">
              <span class="role-tag" :class="roleClass(row.role)">{{ roleText(row.role) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <span class="status-pill" :class="isEnabled(row) ? 'is-on' : 'is-off'">
                {{ statusText(row) }}
              </span>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="280" fixed="right">
            <template #default="{ row }">
              <button class="btn-ghost btn-sm" @click="openEdit(row)">编辑</button>
              <button class="btn-ghost btn-sm"
                      :class="{ 'is-danger': isEnabled(row) }"
                      :disabled="isSelf(row) || updatingId !== null"
                      :title="isSelf(row) ? '不能禁用当前登录账号' : ''"
                      @click="toggleStatus(row)">
                {{ isEnabled(row) ? '禁用' : '启用' }}
              </button>
              <button class="btn-ghost btn-sm" @click="openReset(row)">重置密码</button>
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

    <!-- 新增管理员 -->
    <el-dialog v-model="createVisible" title="新增管理员" width="min(440px, 92vw)"
               :close-on-click-modal="false" class="admin-dialog">
      <el-form label-position="top" @submit.prevent="submitCreate">
        <el-form-item label="用户名">
          <el-input v-model="createForm.username" placeholder="登录用户名，最多 32 位"
                    maxlength="32" autocomplete="off" />
        </el-form-item>
        <el-form-item label="姓名">
          <el-input v-model="createForm.name" placeholder="显示姓名" maxlength="32" />
        </el-form-item>
        <el-form-item label="初始密码">
          <el-input v-model="createForm.password" type="password" show-password
                    placeholder="6–32 位" maxlength="32" autocomplete="new-password" />
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="createForm.role" style="width:100%">
            <el-option v-for="r in ROLE_OPTIONS" :key="r.value" :label="r.label" :value="r.value" />
          </el-select>
        </el-form-item>
      </el-form>

      <p v-if="createError" class="dialog-error">{{ createError }}</p>

      <template #footer>
        <button class="btn-ghost" :disabled="creating" @click="createVisible = false">取消</button>
        <button class="btn-primary" :disabled="creating" @click="submitCreate">
          {{ creating ? '创建中…' : '创建账号' }}
        </button>
      </template>
    </el-dialog>

    <!-- 编辑姓名 / 角色 -->
    <el-dialog v-model="editVisible" title="编辑管理员" width="min(440px, 92vw)"
               :close-on-click-modal="false" class="admin-dialog">
      <el-form label-position="top" @submit.prevent="submitEdit">
        <el-form-item label="用户名">
          <el-input :model-value="editing?.username || ''" disabled />
        </el-form-item>
        <el-form-item label="姓名">
          <el-input v-model="editForm.name" placeholder="显示姓名" maxlength="32" />
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="editForm.role" style="width:100%" :disabled="editingSelf">
            <el-option v-for="r in ROLE_OPTIONS" :key="r.value" :label="r.label" :value="r.value" />
          </el-select>
          <p v-if="editingSelf" class="form-tip">不能在这里修改当前登录账号的角色。</p>
        </el-form-item>
      </el-form>

      <p v-if="editError" class="dialog-error">{{ editError }}</p>

      <template #footer>
        <button class="btn-ghost" :disabled="savingEdit" @click="editVisible = false">取消</button>
        <button class="btn-primary" :disabled="savingEdit" @click="submitEdit">
          {{ savingEdit ? '保存中…' : '保存修改' }}
        </button>
      </template>
    </el-dialog>

    <!-- 重置密码 -->
    <el-dialog v-model="resetVisible" width="min(440px, 92vw)"
               :title="'重置密码' + (resetTarget ? ' · ' + (resetTarget.name || resetTarget.username) : '')"
               :close-on-click-modal="false" class="admin-dialog">
      <el-form label-position="top" @submit.prevent="submitReset">
        <el-form-item label="新密码">
          <el-input v-model="resetForm.newPassword" type="password" show-password
                    placeholder="6–32 位" maxlength="32" autocomplete="new-password" />
        </el-form-item>
        <el-form-item label="确认新密码">
          <el-input v-model="resetForm.confirmPassword" type="password" show-password
                    placeholder="再次输入新密码" maxlength="32" autocomplete="new-password"
                    @keyup.enter="submitReset" />
        </el-form-item>
      </el-form>

      <p v-if="resetError" class="dialog-error">{{ resetError }}</p>

      <template #footer>
        <button class="btn-ghost" :disabled="resetting" @click="resetVisible = false">取消</button>
        <button class="btn-primary" :disabled="resetting" @click="submitReset">
          {{ resetting ? '重置中…' : '确认重置' }}
        </button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 24px;
  flex-wrap: wrap;
  padding: 8px 0 24px;
  margin-bottom: 24px;
  border-bottom: 2px solid var(--ink);
}
.page-head-main { min-width: 0; flex: 1 1 420px; }
.page-title {
  margin: 0;
  font-size: clamp(30px, 4.2vw, 44px);
  line-height: 1.1;
  letter-spacing: -.01em;
}
.page-head-action { margin-bottom: 4px; }

.table-wrap { overflow: hidden; }
.table-wrap :deep(.el-table) {
  font-size: 14px;
  font-variant-numeric: tabular-nums;
}
.table-wrap :deep(th.el-table__cell) {
  font-size: 13px;
  letter-spacing: .02em;
}
.table-wrap :deep(.el-table__header-wrapper th.el-table__cell) {
  border-bottom: 2px solid var(--ink);
}
.table-wrap .btn-ghost {
  padding: 3px 10px;
  font-size: 14px;
  white-space: nowrap;
}
.table-wrap .btn-ghost + .btn-ghost { margin-left: 4px; }
.mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 13px;
  letter-spacing: .02em;
  color: var(--ink-soft);
  white-space: nowrap;
  font-variant-numeric: tabular-nums;
}
.account-id {
  margin-right: 8px;
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
/* 窄屏账号卡：账号 / 姓名·角色 / 状态 / 操作压成一列 */
.account-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 4px 0;
}
.account-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.account-card-name {
  font-family: var(--font-display);
  font-size: 17px;
  font-weight: 700;
  line-height: 1.35;
  word-break: break-all;
}
.account-card-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 13px;
  line-height: 1.6;
}
.account-card-meta .account-card-id {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 12px;
}
.account-card-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 2px;
}
.account-card-actions .btn-ghost { padding: 5px 12px; font-size: 13px; }
.self-tag {
  margin-left: 8px;
  padding: 2px 8px;
  border: 1.5px solid var(--ink);
  color: var(--ink);
  background: var(--lime);
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
}
.role-tag {
  display: inline-block;
  padding: 2px 10px;
  border: 1.5px solid var(--ink);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
}
.role-tag.is-super {
  color: var(--lime);
  background: var(--ink);
  border-color: var(--ink);
}
.role-tag.is-operator {
  color: var(--ink);
  background: #fff;
}
.role-tag.is-finance {
  color: var(--ink-soft);
  background: var(--ink-4);
  border-color: var(--line-2);
}
/* 状态色三段：正常中性 / 异常黑底白字 / 需注意荧光绿 */
.status-pill.is-on {
  color: var(--ink);
  background: #fff;
  border-color: var(--ink);
}
.status-pill.is-off {
  color: #fff;
  background: var(--ink);
  border-color: var(--ink);
}
.btn-ghost.is-danger { color: var(--danger); border-color: var(--danger); }
.btn-ghost.is-danger:hover { color: #fff; background: var(--danger); }
.btn-ghost[disabled] { opacity: .35; cursor: not-allowed; }
.btn-ghost[disabled]:hover { background: transparent; color: var(--ink-mute); }
.error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin: 0 0 16px;
  padding: 10px 16px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 14px;
  color: var(--danger);
}
.admins-error { padding: 48px 24px; text-align: center; }
.admins-error-title {
  margin: 0;
  font-family: var(--font-display);
  font-size: 22px;
  letter-spacing: .02em;
}
.admins-error-text { margin: 12px 0 24px; font-size: 14px; color: var(--ink-mute); }
.pager { display: flex; justify-content: flex-end; margin-top: 16px; }
.dialog-error {
  margin: 0;
  padding: 10px 14px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 14px;
  color: var(--danger);
}
.form-tip {
  margin: 6px 0 0;
  font-size: 14px;
  color: var(--ink-mute);
  line-height: 1.7;
}

/* 窄屏下操作列不再吸边，否则固定列会盖住大半张表 */
@media (max-width: 900px) {
  .table-wrap :deep(.el-table-fixed-column--right) {
    position: static !important;
    box-shadow: none !important;
  }
}
@media (max-width: 640px) {
  .page-head { align-items: flex-start; }
  .page-head-action { width: 100%; }
}
</style>
