<script setup>
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { adminAuth, adminRoleText } from '../store/adminAuth'
import AdminTabs from './AdminTabs.vue'

const router = useRouter()

// 管理端身份只来自 adminAuth；退出只清管理端 token，不碰 C 端 / 商户端登录态。
const admin = computed(() => adminAuth.admin)
const displayName = computed(() => admin.value?.name || admin.value?.username || '管理员')
const roleText = computed(() => adminRoleText(admin.value?.role))

function logout() {
  adminAuth.logout()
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
        <span class="admin-user-name">{{ displayName }}</span>
        <span class="admin-role-tag">{{ roleText }}</span>
        <router-link to="/admin/profile" class="admin-user-link">修改密码</router-link>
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
  /* 与 .page 的 1180px 内容栏对齐，页头品牌和页面标题在同一条竖线上 */
  max-width: 1180px;
  margin: 0 auto;
  min-height: 64px;
  padding: 8px 24px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 16px;
}

/* 管理端 tab 已有 15 个，单行会挤掉右侧管理员/退出；tab 独占第二行并允许换行。 */
.admin-tabs {
  order: 3;
  flex: 1 1 100%;
}

.admin-brand { flex: 0 0 auto; order: 1; }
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
  order: 2;
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: 12px;
  white-space: nowrap;
}
.admin-user-name {
  font-size: 12px;
  letter-spacing: .06em;
  color: var(--text-2);
}
.admin-role-tag {
  padding: 2px 9px;
  border: 1px solid var(--line-2);
  border-radius: 999px;
  background: rgba(201, 162, 39, .08);
  color: var(--gold-4);
  font-size: 10px;
  letter-spacing: .1em;
}
.admin-user-link {
  font-size: 12px;
  letter-spacing: .06em;
  color: var(--text-3);
  text-decoration: none;
  transition: color .2s ease;
}
.admin-user-link:hover { color: var(--gold-4); }
.admin-logout { padding: 7px 16px; }

@media (max-width: 860px) {
  .admin-header-inner {
    flex-wrap: wrap;
    gap: 10px 16px;
    padding: 10px 16px;
  }
  .admin-header-user { margin-left: auto; }
  .admin-user-name { max-width: 120px; overflow: hidden; text-overflow: ellipsis; }
}
</style>
