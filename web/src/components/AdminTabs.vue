<script setup>
import { useRoute } from 'vue-router'

const route = useRoute()
const tabs = [
  { path: '/admin/dashboard', label: '看板' },
  { path: '/admin/orders', label: '订单' },
  { path: '/admin/users', label: '用户' },
  { path: '/admin/reviews', label: '评价' },
  { path: '/admin/refunds', label: '退款处理' },
  { path: '/admin/coupon-task-fails', label: '发券失败' },
  { path: '/admin/merchants', label: '商家' },
  { path: '/admin/recon-diffs', label: '对账差异' },
  { path: '/admin/settlements', label: '结算' },
  { path: '/admin/audit-logs', label: '审计日志' }
]

function active(path) {
  return route.path === path || route.path.startsWith(path + '/')
}
</script>

<template>
  <nav class="admin-tabs">
    <router-link v-for="tab in tabs" :key="tab.path" :to="tab.path"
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
