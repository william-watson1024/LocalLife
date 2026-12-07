<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { adminApi } from '../api'
import { adminAuth, adminRoleText } from '../store/adminAuth'

const router = useRouter()

const me = ref(null)
const loading = ref(true)
const loadError = ref('')

// 优先用 /admin/auth/me 的最新资料；网络失败时退回登录时缓存的 admin，页面仍然可改密/退出。
const adminInfo = computed(() => me.value || adminAuth.admin || {})
const username = computed(() => adminInfo.value.username || '—')
const displayName = computed(() => adminInfo.value.name || '—')
const roleText = computed(() => adminRoleText(adminInfo.value.role))

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const data = await adminApi.me()
    me.value = data
    // 顶栏/tab 读的是 adminAuth，账号资料有更新时同步过去
    adminAuth.updateAdmin(data)
  } catch (e) {
    // 401 已由请求层清 adminAuth 并跳登录页，这里只处理其它失败
    if (e?.unauthorized) return
    loadError.value = e?.kind === 'network'
      ? '网络异常，账号资料可能不是最新'
      : (e?.message || '账号资料加载失败')
  } finally {
    loading.value = false
  }
}

const formRef = ref()
const form = reactive({
  oldPassword: '',
  newPassword: '',
  confirmPassword: ''
})
const saving = ref(false)
const errorText = ref('')

function validateConfirm(rule, value, callback) {
  if (!value) return callback(new Error('请再次输入新密码'))
  if (value !== form.newPassword) return callback(new Error('两次输入的新密码不一致'))
  callback()
}

const rules = {
  oldPassword: [{ required: true, message: '请输入当前密码', trigger: 'blur' }],
  newPassword: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 6, max: 32, message: '新密码长度为 6–32 位', trigger: 'blur' }
  ],
  confirmPassword: [{ validator: validateConfirm, trigger: 'blur' }]
}

async function submit() {
  if (saving.value) return
  errorText.value = ''
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  saving.value = true
  try {
    await adminApi.changePassword({
      oldPassword: form.oldPassword,
      newPassword: form.newPassword
    })
    ElMessage.success('密码修改成功')
    formRef.value?.resetFields()
  } catch (e) {
    errorText.value = e?.kind === 'network'
      ? '网络异常，请稍后重试'
      : (e?.message || '修改失败，请稍后重试')
  } finally {
    saving.value = false
  }
}

function logout() {
  adminAuth.logout()
  router.replace('/admin/login')
}

onMounted(load)
</script>

<template>
  <div class="page">
    <header class="page-head">
      <p class="eyebrow">账号</p>
      <h1 class="page-title">账号<span class="accent-text">设置</span></h1>
      <p class="page-sub">
        管理端登录态与用户端独立。这里可以查看当前管理员身份、修改登录密码或退出管理端。
      </p>
    </header>

    <div class="profile-grid">
      <section v-loading="loading" class="panel profile-card">
        <div class="card-head">
          <h2>账号信息</h2>
          <button class="btn-text" :disabled="loading" @click="load">刷新</button>
        </div>

        <p v-if="loadError" class="inline-error">{{ loadError }}（显示登录时缓存的信息）</p>

        <el-descriptions :column="1" border>
          <el-descriptions-item label="管理员 ID">
            <span class="mono">{{ adminInfo.adminId != null ? '#' + adminInfo.adminId : '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="用户名">
            <span class="mono">{{ username }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="姓名">{{ displayName }}</el-descriptions-item>
          <el-descriptions-item label="角色">
            <span class="role-tag">{{ roleText }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">
            <span class="dim">{{ fmt(adminInfo.createdAt) }}</span>
          </el-descriptions-item>
        </el-descriptions>
      </section>

      <section class="panel profile-card">
        <h2>修改密码</h2>
        <p class="card-sub">新密码长度 6–32 位。修改成功后当前管理端登录仍然有效。</p>

        <el-form ref="formRef" :model="form" :rules="rules" label-position="top"
                 @submit.prevent="submit">
          <el-form-item label="当前密码" prop="oldPassword">
            <el-input v-model="form.oldPassword" type="password" show-password
                      placeholder="输入当前登录密码" maxlength="32"
                      autocomplete="current-password" />
          </el-form-item>

          <el-form-item label="新密码" prop="newPassword">
            <el-input v-model="form.newPassword" type="password" show-password
                      placeholder="6–32 位" maxlength="32"
                      autocomplete="new-password" />
          </el-form-item>

          <el-form-item label="确认新密码" prop="confirmPassword">
            <el-input v-model="form.confirmPassword" type="password" show-password
                      placeholder="再次输入新密码" maxlength="32"
                      autocomplete="new-password" @keyup.enter="submit" />
          </el-form-item>
        </el-form>

        <p v-if="errorText" class="inline-error">{{ errorText }}</p>

        <button class="btn-primary profile-submit" :disabled="saving" @click="submit">
          {{ saving ? '保存中…' : '保存新密码' }}
        </button>
      </section>
    </div>

    <section class="panel logout-card">
      <div>
        <h2>退出管理端</h2>
        <p class="card-sub">只清除管理端登录态，不影响同一浏览器里的用户端或商户端会话。</p>
      </div>
      <button class="btn-ghost" @click="logout">退出登录</button>
    </section>
  </div>
</template>

<style scoped>
.page-head {
  padding: 8px 0 24px;
  margin-bottom: 24px;
  border-bottom: 2px solid var(--ink);
}
.page-title {
  margin: 12px 0 0;
  font-size: clamp(30px, 3.6vw, 42px);
  line-height: 1.12;
  letter-spacing: -.01em;
}
.page-sub {
  margin: 12px 0 0;
  max-width: 880px;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
}
.profile-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr);
  gap: 24px;
  align-items: start;
}
.profile-card { padding: 24px; }
.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}
.profile-card h2,
.logout-card h2 {
  margin: 0 0 16px;
  font-size: 22px;
  letter-spacing: .01em;
}
.card-head h2 { margin: 0; }
.card-sub {
  margin: 0 0 16px;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
}
.mono {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 13px;
  letter-spacing: .02em;
  color: var(--ink-soft);
}
.role-tag {
  display: inline-block;
  padding: 2px 10px;
  border: 1.5px solid var(--ink);
  background: var(--ink);
  color: var(--lime);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .04em;
}
.profile-submit { width: 100%; padding: 12px 22px; }
.inline-error {
  margin: 0 0 16px;
  padding: 10px 14px;
  border: 2px solid var(--danger);
  background: #fff;
  color: var(--danger);
  font-size: 14px;
  line-height: 1.6;
}
.logout-card {
  margin-top: 24px;
  padding: 20px 24px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
}
.logout-card h2 { margin-bottom: 6px; }
.logout-card .card-sub { margin: 0; }

@media (max-width: 900px) {
  .profile-grid { grid-template-columns: minmax(0, 1fr); }
}
@media (max-width: 560px) {
  .logout-card { align-items: flex-start; flex-direction: column; }
}
</style>
