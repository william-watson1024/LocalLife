<script setup>
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { adminAuth, normalizeAdminRole } from '../store/adminAuth'

const route = useRoute()

// roles 与管理端路由 meta.roles 保持同一口径：
// 所有角色看板/订单；运营（2）管用户/评价/商家/发券失败；
// 财务（3）管退款/对账/结算；超级管理员（1）全部 + 管理员账号。
const tabs = [
  { path: '/admin/dashboard', label: '看板', roles: [1, 2, 3] },
  { path: '/admin/orders', label: '订单', roles: [1, 2, 3] },
  { path: '/admin/users', label: '用户', roles: [1, 2] },
  { path: '/admin/reviews', label: '评价', roles: [1, 2] },
  { path: '/admin/merchants', label: '商家', roles: [1, 2] },
  { path: '/admin/coupon-task-fails', label: '发券失败', roles: [1, 2] },
  { path: '/admin/refunds', label: '退款处理', roles: [1, 3] },
  { path: '/admin/recon-diffs', label: '对账差异', roles: [1, 3] },
  { path: '/admin/settlements', label: '结算', roles: [1, 3] },
  { path: '/admin/audit-logs', label: '审计日志', roles: [1] },
  { path: '/admin/admins', label: '管理员账号', roles: [1] }
]

const role = computed(() => normalizeAdminRole(adminAuth.admin?.role))
const visibleTabs = computed(() => tabs.filter((tab) => tab.roles.includes(role.value)))

function active(path) {
  return route.path === path || route.path.startsWith(path + '/')
}
</script>

<template>
  <nav class="admin-tabs">
    <router-link v-for="tab in visibleTabs" :key="tab.path" :to="tab.path"
                 class="admin-tab" :class="{ active: active(tab.path) }">
      {{ tab.label }}
    </router-link>
  </nav>
</template>

<style scoped>
.admin-tabs {
  display: flex;
  min-width: 0;
  flex: 1 1 auto;
  gap: 8px;
  margin: 0;
  overflow-x: auto;
  scrollbar-width: none;
}
.admin-tabs::-webkit-scrollbar { display: none; }
.admin-tab {
  padding: 7px 16px;
  border-radius: 999px;
  font-size: 12px;
  letter-spacing: .08em;
  color: var(--text-2);
  border: 1px solid var(--line);
  white-space: nowrap;
  transition: color .2s ease, border-color .2s ease, background .2s ease;
}
.admin-tab:hover { color: var(--gold-4); border-color: var(--line-2); }
.admin-tab.active {
  color: var(--gold-4);
  border-color: var(--line-2);
  background: rgba(201, 162, 39, .08);
}
</style>
