<script setup>
import { computed, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { auth } from './store/auth'
import { cart } from './store/cart'
import AdminHeader from './components/AdminHeader.vue'
import AgentLauncher from './components/agent/AgentLauncher.vue'
import UserNotifications from './components/UserNotifications.vue'

const route = useRoute()
const router = useRouter()

// 管理端是独立外壳：/admin/** 不渲染 C 端导航、购物车角标、通知和助手。
// /admin/login 也属于管理端（adminLogin），但它不是业务页，不套 AdminHeader。
// 管理端昵称/角色/退出全部由 AdminHeader 读 adminAuth 负责，这里不碰 C 端 auth.user。
const isAdminArea = computed(() => !!(route.meta.admin || route.meta.adminLogin))
const showAdminHeader = computed(() => !!route.meta.admin && !route.meta.adminLogin)

// 角标只在 C 端页面显示；商户工作台用商户 token，管理端是管理员身份，都不刷新购物车。
const showCartBadge = computed(() =>
  !!auth.token && !route.meta.merchant && !isAdminArea.value && cart.count > 0
)
const cartBadge = computed(() => (cart.count > 99 ? '99+' : String(cart.count)))

function refreshCartCount() {
  if (!auth.token || route.meta.merchant || isAdminArea.value) return
  cart.refresh()
}

// 登录后、路由切换、加购后都要刷新角标；退出登录时清空。
watch(() => route.fullPath, refreshCartCount)
watch(() => auth.token, (token) => {
  if (!token) cart.reset()
  else if (!isAdminArea.value) cart.refresh()
})
onMounted(refreshCartCount)
// 商户核销台是独立身份，不显示 C 端导航。
// 用路由元信息而不是 path.startsWith('/merchant')：后者会误伤 /merchants、/merchants/1。
// 登录/找回密码是未登录也能进的整屏页面，同样不显示导航。
const showNav = computed(() =>
  !isAdminArea.value && !['/login', '/reset-password'].includes(route.path) && !route.meta.merchant
)

const links = [
  { path: '/merchants', label: '商家' },
  { path: '/products', label: '套餐' },
  { path: '/coupons', label: '优惠券' }
]

// 头像用昵称首字，不涉及上传；账号相关入口都收进这个菜单
const avatarText = computed(() => (auth.user?.nickname || '我').slice(0, 1))

function onUserCommand(command) {
  if (command === 'logout') return logout()
  const paths = { orders: '/orders', favorites: '/favorites', profile: '/profile' }
  if (paths[command]) router.push(paths[command])
}

function logout() {
  auth.logout()
  router.push('/login')
}
</script>

<template>
  <AdminHeader v-if="showAdminHeader" />

  <header v-else-if="showNav" class="nav">
    <div class="nav-inner">
      <router-link to="/merchants" class="brand">
        <span class="brand-mark"></span>
        <span class="brand-name">本地生活</span>
      </router-link>

      <nav class="nav-links">
        <router-link
          v-for="l in links"
          :key="l.path"
          :to="l.path"
          class="nav-link"
          :class="{ active: route.path.startsWith(l.path) }"
        >{{ l.label }}</router-link>
        <router-link
          to="/cart"
          class="nav-link nav-cart"
          :class="{ active: route.path === '/cart' || route.path.startsWith('/checkout/cart/') }"
        >
          购物车
          <span v-if="showCartBadge" class="nav-cart-badge">{{ cartBadge }}</span>
        </router-link>
      </nav>

      <div class="nav-user">
        <UserNotifications v-if="auth.token" />
        <el-dropdown v-if="auth.token" trigger="click" placement="bottom-end"
                     popper-class="nav-popper" @command="onUserCommand">
          <button type="button" class="nav-account">
            <span class="nav-avatar" aria-hidden="true">{{ avatarText }}</span>
            <span class="nav-user-name">{{ auth.user?.nickname || '我的' }}</span>
            <span class="nav-caret" aria-hidden="true">▾</span>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="orders">我的订单</el-dropdown-item>
              <el-dropdown-item command="favorites">我的收藏</el-dropdown-item>
              <el-dropdown-item command="profile">个人中心</el-dropdown-item>
              <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <router-link v-else to="/login" class="nav-login">登录</router-link>
      </div>
    </div>
  </header>

  <router-view v-slot="{ Component }">
    <transition name="fade" mode="out-in">
      <component :is="Component" />
    </transition>
  </router-view>

  <AgentLauncher v-if="!isAdminArea" />
</template>

<style>
.fade-enter-active, .fade-leave-active { transition: opacity .18s ease, transform .18s ease; }
.fade-enter-from { opacity: 0; transform: translateY(6px); }
.fade-leave-to { opacity: 0; }

.nav-user-name {
  font-size: 14px;
  color: rgba(255, 255, 255, .82);
  text-decoration: none;
  transition: color .16s ease;
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.nav-user-name:hover { color: var(--lime); }

/* 账号入口：头像 + 昵称，点开才是个人中心 / 订单 / 收藏 / 退出 */
.nav-account {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  padding: 5px 8px 5px 5px;
  border: 1px solid transparent;
  border-radius: 999px;
  background: transparent;
  color: #fff;
  cursor: pointer;
  transition: border-color .16s ease, background .16s ease;
}
.nav-account:hover { border-color: rgba(255, 255, 255, .28); background: rgba(255, 255, 255, .06); }
.nav-avatar {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  border-radius: 50%;
  background: var(--lime);
  color: var(--ink);
  font-family: var(--font-display);
  font-size: 14px;
  font-weight: 700;
  line-height: 1;
}
.nav-caret { font-size: 10px; color: rgba(255, 255, 255, .6); }
.nav-login { color: #fff; font-size: 14px; text-decoration: none; border-bottom: 1px solid rgba(255, 255, 255, .5); }

/* 下拉菜单被 teleport 到 body，全局样式才够得到 */
.nav-popper {
  border: 2px solid var(--ink) !important;
  border-radius: 0 !important;
  box-shadow: none !important;
}
.nav-popper .el-dropdown-menu { padding: 6px; }
.nav-popper .el-dropdown-menu__item {
  padding: 8px 16px;
  border-radius: 0;
  font-family: var(--font-sans);
  font-size: 14px;
  font-weight: 600;
  color: var(--text-1);
}
.nav-popper .el-dropdown-menu__item:not(.is-disabled):focus {
  background: var(--lime);
  color: var(--ink);
}
.nav-popper .el-dropdown-menu__item--divided { border-top-color: var(--line-2); }

.nav-cart { display: inline-flex; align-items: center; gap: 7px; }
.nav-cart-badge {
  min-width: 16px;
  height: 16px;
  padding: 0 4px;
  border-radius: 999px;
  background: var(--danger);
  color: #fff;
  font-size: 9.5px;
  font-weight: 600;
  line-height: 16px;
  text-align: center;
  letter-spacing: 0;
}
</style>

<style scoped>
/* 手机窄屏下导航第二行可横向滚动，收紧间距让入口尽量一屏放下 */
@media (max-width: 420px) {
  .nav-links { gap: 12px; }
  .nav-user-name { display: none; }
}
</style>
