<script setup>
import { useRouter } from 'vue-router'
import { auth } from '../store/auth'
import AdminTabs from './AdminTabs.vue'

const router = useRouter()

// 管理端退出只清 C 端登录态（管理员 token 就是 C 端 token，只是入口不同），
// 然后回管理端登录页，而不是 C 端 /login。
function logout() {
  auth.logout()
  router.replace('/admin/login')
}
</script>

<template>
  <header class="admin-header">
    <div class="admin-header-inner">
      <router-link to="/admin/dashboard" class="brand admin-brand">
        <span class="brand-mark"></span>
        <span class="brand-name">本地生活</span>
        <span class="admin-brand-sep">·</span>
        <span class="admin-brand-tag">管理端</span>
      </router-link>

      <AdminTabs />

      <div class="admin-header-user">
        <span class="admin-user-name">{{ auth.user?.nickname || '管理员' }}</span>
        <button type="button" class="btn-ghost admin-logout" @click="logout">退出</button>
      </div>
    </div>
  </header>
</template>

<style scoped>
.admin-header {
  position: sticky;
  top: 0;
  z-index: 100;
  backdrop-filter: blur(18px) saturate(140%);
  background: rgba(5, 5, 6, .82);
  border-bottom: 1px solid var(--line);
}

.admin-header-inner {
  max-width: 1360px;
  margin: 0 auto;
  min-height: 64px;
  padding: 0 24px;
  display: flex;
  align-items: center;
  gap: 16px;
}

.admin-brand { flex: 0 0 auto; }
.admin-brand-sep { color: var(--text-3); font-size: 13px; }
.admin-brand-tag {
  padding: 2px 9px;
  border: 1px solid var(--line-2);
  border-radius: 999px;
  background: rgba(201, 162, 39, .08);
  color: var(--gold-4);
  font-size: 10px;
  letter-spacing: .2em;
  white-space: nowrap;
}

.admin-header-user {
  margin-left: auto;
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: 14px;
  white-space: nowrap;
}
.admin-user-name {
  font-size: 12px;
  letter-spacing: .06em;
  color: var(--text-3);
}
.admin-logout { padding: 7px 16px; }

@media (max-width: 860px) {
  .admin-header-inner {
    flex-wrap: wrap;
    gap: 10px 16px;
    padding: 10px 16px;
  }
  .admin-header-user { margin-left: auto; }
}
</style>
