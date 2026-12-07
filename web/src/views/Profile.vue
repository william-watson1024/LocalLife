<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { userApi } from '../api'
import { auth } from '../store/auth'
import AccountLayout from '../components/AccountLayout.vue'
import AccountPasswordForm from '../components/AccountPasswordForm.vue'

const router = useRouter()

const loading = ref(true)
const profile = ref(null)
const nickname = ref('')
const savingNickname = ref(false)

const tabs = [
  { key: 'profile', label: '个人资料' },
  { key: 'password', label: '修改密码' }
]
const tab = ref('profile')

// 没有头像列，用昵称首字做装饰性字母，不涉及上传
const monogram = computed(() => (profile.value?.nickname || '我').slice(0, 1))

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')

async function load() {
  loading.value = true
  try {
    const p = await userApi.me()
    profile.value = p
    nickname.value = p.nickname || ''
  } catch {
    // 请求层已提示；保持空态，避免把旧资料当成本次结果
  } finally {
    loading.value = false
  }
}

async function saveNickname() {
  if (savingNickname.value) return
  const value = nickname.value.trim()
  if (!value) return ElMessage.warning('昵称不能为空')
  if (value.length > 8) return ElMessage.warning('昵称最多 8 个字符')

  savingNickname.value = true
  try {
    const p = await userApi.updateMe({ nickname: value })
    profile.value = p
    nickname.value = p.nickname || ''
    // 顶部导航显示的是登录时缓存的昵称，保存后同步一下
    auth.updateNickname(p.nickname)
    ElMessage.success('昵称已更新')
  } catch {
    // 业务错误（空/超长）已由请求层提示
  } finally {
    savingNickname.value = false
  }
}

function logout() {
  auth.logout()
  router.push('/login')
}

onMounted(load)
</script>

<template>
  <AccountLayout
    title="我的"
    accent="账户"
    :tabs="tabs"
    v-model:tab="tab"
    @logout="logout"
  >
    <template #identity>
      <p v-if="loading" class="acc-hint">加载中…</p>
      <p v-else-if="!profile" class="acc-hint">资料加载失败，请刷新重试</p>
      <div v-else class="acc-id">
        <div class="acc-monogram" aria-hidden="true">{{ monogram }}</div>
        <div class="acc-id-body">
          <div class="acc-name-line">
            <h2 class="acc-name">{{ profile.nickname || '未设置昵称' }}</h2>
            <span v-if="profile.isAdmin" class="chip">管理员</span>
          </div>
          <p class="acc-meta">手机号 <span class="acc-num">{{ profile.phone }}</span></p>
          <p class="acc-meta">注册于 <span class="acc-num">{{ fmt(profile.createdAt) }}</span></p>
        </div>
      </div>
    </template>

    <template #profile>
      <div class="acc-panel">
        <h2 class="acc-panel-title">昵称</h2>
        <el-form label-position="top" @submit.prevent="saveNickname">
          <el-form-item label="显示名称">
            <el-input v-model="nickname" maxlength="8" show-word-limit size="large"
                      placeholder="请输入昵称" aria-label="昵称" />
          </el-form-item>
        </el-form>
        <div class="acc-actions">
          <button class="btn-primary" type="button" :disabled="savingNickname || !profile" @click="saveNickname">
            {{ savingNickname ? '保存中…' : '保存昵称' }}
          </button>
        </div>
      </div>
    </template>

    <template #password>
      <div class="acc-panel">
        <h2 class="acc-panel-title">修改密码</h2>
        <AccountPasswordForm :submit="userApi.changePassword" />
      </div>
    </template>
  </AccountLayout>
</template>

<style scoped>
.acc-hint { margin: 0; font-size: 14px; color: var(--ink-mute); }

.acc-id { display: flex; align-items: center; gap: 16px; }
.acc-monogram {
  display: grid;
  place-items: center;
  flex: 0 0 56px;
  width: 56px;
  height: 56px;
  border: 2px solid var(--ink);
  background: var(--lime);
  font-family: var(--font-display);
  font-size: 24px;
  font-weight: 700;
  color: var(--ink);
}
.acc-id-body { min-width: 0; }
.acc-name-line { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.acc-name {
  margin: 0;
  font-size: 22px;
  line-height: 1.3;
  overflow-wrap: anywhere;
}
.acc-meta { margin: 6px 0 0; font-size: 13px; color: var(--ink-mute); }
.acc-num { color: var(--ink-soft); font-variant-numeric: tabular-nums; }

.acc-panel-title { margin: 0 0 20px; font-size: 20px; }
.acc-actions { display: flex; justify-content: flex-end; margin-top: 8px; }

@media (max-width: 860px) {
  .acc-actions button { width: 100%; }
}
</style>
