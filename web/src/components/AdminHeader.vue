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
        <span class="brand-mark" aria-hidden="true"></span>
        <span class="brand-name">本地生活</span>
        <span class="admin-brand-tag">管理端</span>
      </router-link>

      <div class="admin-header-user">
        <span class="admin-user-name">{{ displayName }}</span>
        <span class="admin-role-tag">{{ roleText }}</span>
        <router-link to="/admin/profile" class="admin-user-link">修改密码</router-link>
        <button type="button" class="admin-logout" @click="logout">退出</button>
      </div>

      <AdminTabs />
    </div>
  </header>
</template>

<style scoped>
/* 与 C 端导航同一语言：整条黑板 + 荧光绿选中 pill。
   黑底上的焦点环也必须是荧光绿，否则全局黑描边会消失。 */
.admin-header {
  position: sticky;
  top: 0;
  z-index: 100;
  background: var(--ink);
  border-bottom: 2px solid var(--ink);
  color: #fff;
}

.admin-header-inner {
  /* 与 .page 的 1180px 内容栏对齐，页头品牌和页面标题在同一条竖线上 */
  max-width: 1180px;
  margin: 0 auto;
  padding: 16px 24px 12px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 24px;
}

/* 导航独占品牌行下方：一级分组一行、二级页面一行，不再和右边管理员/退出抢宽度。 */
.admin-tabs {
  order: 3;
  flex: 1 1 100%;
  min-width: 0;
  margin-top: 2px;
}

.admin-brand { order: 1; flex: 0 0 auto; gap: 8px; color: #fff; }
.admin-brand .brand-name { font-size: 20px; color: #fff; }
.admin-brand-tag {
  margin-left: 4px;
  padding: 4px 8px;
  border: 1px solid rgba(255, 255, 255, .38);
  border-radius: 0;
  font-size: 11px;
  font-weight: 600;
  line-height: 1.6;
  letter-spacing: .08em;
  color: rgba(255, 255, 255, .72);
  white-space: nowrap;
}

.admin-header-user {
  margin-left: auto;
  order: 2;
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: 16px;
  white-space: nowrap;
}
.admin-user-name {
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  font-size: 13px;
  font-weight: 600;
  color: rgba(255, 255, 255, .82);
}
.admin-role-tag {
  padding: 4px 8px;
  border: 1px solid rgba(217, 255, 74, .52);
  border-radius: 0;
  font-size: 11px;
  font-weight: 700;
  line-height: 1.6;
  letter-spacing: .06em;
  color: var(--lime);
}
.admin-user-link {
  font-size: 13px;
  color: rgba(255, 255, 255, .62);
  text-decoration: none;
  transition: color .16s ease;
}
.admin-user-link:hover { color: var(--lime); }
.admin-logout {
  padding: 8px 16px;
  border: 2px solid rgba(255, 255, 255, .82);
  border-radius: 0;
  background: transparent;
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: 700;
  letter-spacing: .06em;
  color: #fff;
  cursor: pointer;
  transition: background .16s ease, border-color .16s ease, color .16s ease;
}
.admin-logout:hover {
  border-color: var(--lime);
  background: var(--lime);
  color: var(--ink);
}
.admin-header :focus-visible { outline-color: var(--lime); }

@media (max-width: 760px) {
  /* 手机上顶栏是「品牌 + 分区 + 页面」三行（约 150px），吸顶会长期吃掉 18% 屏幕，
     改为跟随页面滚动，内容区拿回整屏高度。 */
  .admin-header { position: static; }
  .admin-header-inner { padding: 12px 16px 8px; gap: 6px 16px; }
  .admin-brand .brand-name { font-size: 18px; }
  .admin-role-tag,
  .admin-user-link { display: none; }
  .admin-user-name { max-width: 104px; }
  .admin-header-user { gap: 12px; }
}

@media (max-width: 420px) {
  .admin-brand-tag { display: none; }
  .admin-user-name { max-width: 88px; }
  .admin-logout { padding: 8px 12px; }
}
</style>
