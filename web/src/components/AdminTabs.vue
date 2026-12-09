<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { adminAuth, normalizeAdminRole } from '../store/adminAuth'

const route = useRoute()
const subNav = ref(null)

// 15 个入口按业务域分成 5 组：一级只放分组，二级只放当前组的页面。
// roles 与路由 meta.roles 保持同一口径：所有角色看板/订单；运营（2）管用户/商家/售后工单/评价/发券失败/平台券/活动/公告；
// 财务（3）管退款/对账/结算；超级管理员（1）全部 + 审计日志 + 管理员账号。
// 分组只改排法，不改任何一条路由、不改任何一个 roles。
const GROUPS = [
  {
    key: 'home',
    label: '看板',
    items: [
      { path: '/admin/dashboard', label: '看板', roles: [1, 2, 3] }
    ]
  },
  {
    key: 'trade',
    label: '交易',
    items: [
      { path: '/admin/orders', label: '订单', roles: [1, 2, 3] },
      { path: '/admin/refunds', label: '退款处理', roles: [1, 3] },
      { path: '/admin/recon-diffs', label: '对账差异', roles: [1, 3] },
      { path: '/admin/settlements', label: '结算', roles: [1, 3] }
    ]
  },
  {
    key: 'ops',
    label: '业务',
    items: [
      { path: '/admin/users', label: '用户', roles: [1, 2] },
      { path: '/admin/merchants', label: '商家', roles: [1, 2] },
      { path: '/admin/after-sales', label: '售后工单', roles: [1, 2] },
      { path: '/admin/reviews', label: '评价', roles: [1, 2] }
    ]
  },
  {
    key: 'mkt',
    label: '营销',
    items: [
      { path: '/admin/platform-coupons', label: '平台券', roles: [1, 2] },
      { path: '/admin/activities', label: '活动', roles: [1, 2] },
      { path: '/admin/announcements', label: '公告', roles: [1, 2] },
      { path: '/admin/coupon-task-fails', label: '发券失败', roles: [1, 2] }
    ]
  },
  {
    key: 'sys',
    label: '系统',
    items: [
      { path: '/admin/audit-logs', label: '审计日志', roles: [1] },
      { path: '/admin/admins', label: '管理员账号', roles: [1] }
    ]
  }
]

const role = computed(() => normalizeAdminRole(adminAuth.admin?.role))

// 先按角色过滤子项，再丢掉空组：某角色看不到任何子项的分组整组不渲染。
const groups = computed(() =>
  GROUPS
    .map((group) => ({ ...group, items: group.items.filter((tab) => tab.roles.includes(role.value)) }))
    .filter((group) => group.items.length > 0)
)

// 详情页（/admin/merchants/1、/admin/coupon-task-fails/1）靠 startsWith 归到父项，高亮不丢。
function isActive(path) {
  return route.path === path || route.path.startsWith(path + '/')
}

const activeGroup = computed(
  () => groups.value.find((group) => group.items.some((tab) => isActive(tab.path))) || null
)

// 过滤后只剩一个子项的分组没有「二级」可言：一级直接当链接用，标题用页面自己的名字。
function groupLabel(group) {
  return group.items.length === 1 ? group.items[0].label : group.label
}

// 二级只显示当前分组的页面（1 项的分组上一级已是直达链接，这里不再重复）。
const subItems = computed(() => {
  const group = activeGroup.value
  return group && group.items.length > 1 ? group.items : []
})

// 极端窄屏（<320）二级仍可能横向溢出，切页后把当前项滚进视野。
function scrollActiveIntoView() {
  nextTick(() => {
    const active = subNav.value?.querySelector('.admin-tab.active')
    if (active) active.scrollIntoView({ block: 'nearest', inline: 'nearest' })
  })
}
watch(() => route.path, scrollActiveIntoView, { immediate: true })
</script>

<template>
  <div class="admin-tabs">
    <nav class="admin-groups" aria-label="管理端分区">
      <router-link v-for="group in groups" :key="group.key" :to="group.items[0].path"
                   class="admin-group" :data-testid="'admin-tab-group-' + group.key"
                   :class="{ active: activeGroup && activeGroup.key === group.key }"
                   :aria-current="group.items.length === 1 && isActive(group.items[0].path) ? 'page' : undefined">
        {{ groupLabel(group) }}
      </router-link>
    </nav>

    <nav v-if="subItems.length" ref="subNav" class="admin-sub" aria-label="管理端导航">
      <router-link v-for="tab in subItems" :key="tab.path" :to="tab.path"
                   class="admin-tab" :data-testid="'admin-tab-' + tab.path.split('/').pop()"
                   :class="{ active: isActive(tab.path) }"
                   :aria-current="isActive(tab.path) ? 'page' : undefined">
        {{ tab.label }}
      </router-link>
    </nav>
  </div>
</template>

<style scoped>
/* 两级导航：一级「看板/交易/业务/营销/系统」用文字 + 荧光绿下划线，二级是当前分组的页面。
   一级最多 5 项、二级最多 4 项，1440/1024/390 都能一屏放下，不再需要横向滚动。 */
.admin-tabs {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.admin-groups {
  display: flex;
  align-items: center;
  gap: 22px;
  min-width: 0;
  padding: 2px 0 0;
  overflow-x: auto;
  scrollbar-width: none;
}
.admin-groups::-webkit-scrollbar { display: none; }

.admin-group {
  flex: 0 0 auto;
  padding: 5px 0 5px;
  border-bottom: 2px solid transparent;
  font-size: 15px;
  font-weight: 800;
  line-height: 1.4;
  letter-spacing: .04em;
  color: rgba(255, 255, 255, .58);
  text-decoration: none;
  white-space: nowrap;
  transition: color .16s ease, border-color .16s ease;
}
.admin-group:hover { color: #fff; }
.admin-group.active { color: #fff; border-bottom-color: var(--lime); }

/* 方角 chip，选中荧光绿实底黑字，和整站的 2px 描边 / 方角一致 */
.admin-sub {
  display: flex;
  gap: 6px;
  min-width: 0;
  padding: 0 0 2px;
  overflow-x: auto;
  overscroll-behavior-x: contain;
  scrollbar-width: none;
}
.admin-sub::-webkit-scrollbar { display: none; }

.admin-tab {
  flex: 0 0 auto;
  padding: 6px 12px;
  border: 1px solid rgba(255, 255, 255, .18);
  border-radius: 0;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.4;
  color: rgba(255, 255, 255, .68);
  text-decoration: none;
  white-space: nowrap;
  transition: color .16s ease, border-color .16s ease, background .16s ease;
}
.admin-tab:hover {
  color: #fff;
  border-color: rgba(255, 255, 255, .55);
  background: rgba(255, 255, 255, .10);
}
.admin-tab.active {
  color: var(--ink);
  border-color: var(--lime);
  background: var(--lime);
  font-weight: 800;
}
.admin-tabs :focus-visible { outline-color: var(--lime); }

@media (max-width: 1180px) {
  .admin-groups { gap: 18px; }
  .admin-tab { padding: 6px 10px; }
}

@media (max-width: 760px) {
  .admin-groups { gap: 16px; }
  .admin-group { padding: 4px 0; font-size: 14px; }
  .admin-tab { padding: 5px 10px; }
}
</style>
