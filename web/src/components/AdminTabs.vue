<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { adminAuth, normalizeAdminRole } from '../store/adminAuth'

const route = useRoute()
const nav = ref(null)

// roles 与管理端路由 meta.roles 保持同一口径：
// 所有角色看板/订单；运营（2）管用户/售后工单/评价/商家/发券失败；
// 财务（3）管退款/对账/结算；超级管理员（1）全部 + 管理员账号。
const tabs = [
  { path: '/admin/dashboard', label: '看板', roles: [1, 2, 3] },
  { path: '/admin/orders', label: '订单', roles: [1, 2, 3] },
  { path: '/admin/users', label: '用户', roles: [1, 2] },
  { path: '/admin/after-sales', label: '售后工单', roles: [1, 2] },
  { path: '/admin/reviews', label: '评价', roles: [1, 2] },
  { path: '/admin/merchants', label: '商家', roles: [1, 2] },
  { path: '/admin/coupon-task-fails', label: '发券失败', roles: [1, 2] },
  { path: '/admin/platform-coupons', label: '平台券', roles: [1, 2] },
  { path: '/admin/activities', label: '活动', roles: [1, 2] },
  { path: '/admin/announcements', label: '公告', roles: [1, 2] },
  { path: '/admin/refunds', label: '退款处理', roles: [1, 3] },
  { path: '/admin/recon-diffs', label: '对账差异', roles: [1, 3] },
  { path: '/admin/settlements', label: '结算', roles: [1, 3] },
  { path: '/admin/audit-logs', label: '审计日志', roles: [1] },
  { path: '/admin/admins', label: '管理员账号', roles: [1] }
]

const role = computed(() => normalizeAdminRole(adminAuth.admin?.role))
const visibleTabs = computed(() => tabs.filter((tab) => tab.roles.includes(role.value)))

// 管理端 tab 较多，窄屏/长角色名时会横向滚动。切页后把当前 tab 滚到可见区，
// 否则在「管理员账号」「审计日志」这类末尾页面看不到激活项。
function scrollActiveIntoView() {
  nextTick(() => {
    const active = nav.value?.querySelector('.admin-tab.active')
    // nearest：只滚到刚好看得见，避免把开头几个 tab 顶出视野
    if (active) active.scrollIntoView({ block: 'nearest', inline: 'nearest' })
  })
}
watch(() => route.path, scrollActiveIntoView, { immediate: true })

function active(path) {
  return route.path === path || route.path.startsWith(path + '/')
}
</script>

<template>
  <nav ref="nav" class="admin-tabs">
    <router-link v-for="tab in visibleTabs" :key="tab.path" :to="tab.path"
                 class="admin-tab" :class="{ active: active(tab.path) }">
      {{ tab.label }}
    </router-link>
  </nav>
</template>

<style scoped>
/* 15 个 tab 在窄屏折行会把页头撑到 300px+，改成单行横向滚动（激活项自动滚入视野） */
.admin-tabs {
  display: flex;
  min-width: 0;
  flex: 1 1 100%;
  flex-wrap: nowrap;
  gap: 6px;
  margin: 0;
  padding-bottom: 1px;
  overflow-x: auto;
  overscroll-behavior-x: contain;
  scrollbar-width: none;
}
.admin-tabs::-webkit-scrollbar { display: none; }
.admin-tab {
  flex: 0 0 auto;
  padding: 7px 14px;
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
