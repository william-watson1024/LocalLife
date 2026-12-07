<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { adminApi } from '../api'
import { adminAuth, adminRoleText } from '../store/adminAuth'
import AccountLayout from '../components/AccountLayout.vue'
import AccountPasswordForm from '../components/AccountPasswordForm.vue'

const router = useRouter()

const me = ref(null)
const loading = ref(true)
const loadError = ref('')

// 优先用 /admin/auth/me 的最新资料；网络失败时退回登录时缓存的 admin，页面仍然可改密/退出。
const adminInfo = computed(() => me.value || adminAuth.admin || {})
const username = computed(() => adminInfo.value.username || '—')
const displayName = computed(() => adminInfo.value.name || '—')
const roleText = computed(() => adminRoleText(adminInfo.value.role))

const tabs = [
  { key: 'info', label: '账号信息' },
  { key: 'password', label: '修改密码' }
]
const tab = ref('info')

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

function logout() {
  adminAuth.logout()
  router.replace('/admin/login')
}

onMounted(load)
</script>

<template>
  <AccountLayout
    title="账号"
    accent="设置"
    :tabs="tabs"
    v-model:tab="tab"
    @logout="logout"
  >
    <template #identity>
      <div class="acc-id">
        <div class="acc-monogram" aria-hidden="true">{{ displayName.slice(0, 1) }}</div>
        <div class="acc-id-body">
          <h2 class="acc-name">{{ displayName }}</h2>
          <p class="acc-meta"><span class="acc-role">{{ roleText }}</span></p>
          <p class="acc-meta">账号 <span class="acc-num">{{ username }}</span></p>
        </div>
      </div>
    </template>

    <template #info>
      <div class="acc-panel">
        <div class="acc-panel-head">
          <h2 class="acc-panel-title">账号信息</h2>
          <button class="btn-text" :disabled="loading" @click="load">刷新</button>
        </div>

        <p v-if="loadError" class="acc-error">{{ loadError }}（显示登录时缓存的信息）</p>

        <el-descriptions :column="1" border>
          <el-descriptions-item label="管理员 ID">
            <span class="acc-num">{{ adminInfo.adminId != null ? '#' + adminInfo.adminId : '—' }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="用户名">
            <span class="acc-num">{{ username }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="姓名">{{ displayName }}</el-descriptions-item>
          <el-descriptions-item label="角色">
            <span class="acc-role">{{ roleText }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <p class="acc-note">账号信息由超级管理员维护，这里只能改自己的密码。</p>
      </div>
    </template>

    <template #password>
      <div class="acc-panel">
        <h2 class="acc-panel-title">修改密码</h2>
        <AccountPasswordForm :submit="adminApi.changePassword" />
      </div>
    </template>
  </AccountLayout>
</template>

<style scoped>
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
.acc-name { margin: 0; font-size: 22px; line-height: 1.3; overflow-wrap: anywhere; }
.acc-meta { margin: 6px 0 0; font-size: 13px; color: var(--ink-mute); }
.acc-num { color: var(--ink-soft); font-variant-numeric: tabular-nums; }
.acc-role {
  display: inline-block;
  padding: 2px 8px;
  border: 1.5px solid var(--ink);
  font-size: 12px;
  font-weight: 700;
  color: var(--ink);
  background: var(--lime);
}

.acc-panel-head { display: flex; align-items: center; justify-content: space-between; gap: 16px; }
.acc-panel-title { margin: 0 0 20px; font-size: 20px; }
.acc-panel-head .acc-panel-title { margin-bottom: 20px; }
.acc-error {
  margin: 0 0 16px;
  padding: 10px 14px;
  border: 2px solid var(--danger);
  font-size: 14px;
  line-height: 1.6;
  color: var(--danger);
}
.acc-note { margin: 18px 0 0; font-size: 13px; line-height: 1.8; color: var(--ink-mute); }
</style>
