<script setup>
import { computed, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { auth } from './store/auth'
import { cart } from './store/cart'
import AgentLauncher from './components/agent/AgentLauncher.vue'
import UserNotifications from './components/UserNotifications.vue'

const route = useRoute()
const router = useRouter()

// 角标只在 C 端页面显示；商户工作台用商户 token，和购物车不是一套身份。
const showCartBadge = computed(() => !!auth.token && !route.meta.merchant && cart.count > 0)
const cartBadge = computed(() => (cart.count > 99 ? '99+' : String(cart.count)))

function refreshCartCount() {
  if (!auth.token || route.meta.merchant) return
  cart.refresh()
}

// 登录后、路由切换、加购后都要刷新角标；退出登录时清空。
watch(() => route.fullPath, refreshCartCount)
watch(() => auth.token, (token) => {
  if (token) cart.refresh()
  else cart.reset()
})
onMounted(refreshCartCount)
// 商户核销台是独立身份，不显示 C 端导航。
// 用路由元信息而不是 path.startsWith('/merchant')：后者会误伤 /merchants、/merchants/1。
// 登录/找回密码是未登录也能进的整屏页面，同样不显示导航。
const showNav = computed(() => !['/login', '/reset-password'].includes(route.path) && !route.meta.merchant)

const links = [
  { path: '/merchants', label: '商家' },
  { path: '/products', label: '套餐' },
  { path: '/coupons', label: '优惠券' },
  { path: '/orders', label: '订单' },
  { path: '/favorites', label: '收藏' },
  { path: '/profile', label: '我的' }
]

function logout() {
  auth.logout()
  router.push('/login')
}
</script>

<template>
  <header v-if="showNav" class="nav">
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
        <router-link
          v-if="auth.user?.isAdmin"
          to="/admin/refunds"
          class="nav-link"
          :class="{ active: route.path.startsWith('/admin') }"
        >后台</router-link>
      </nav>

      <div class="nav-user">
        <UserNotifications v-if="auth.token" />
        <router-link to="/profile" class="nav-user-name">{{ auth.user?.nickname || '我的' }}</router-link>
        <button class="btn-ghost" @click="logout">退出</button>
      </div>
    </div>
  </header>

  <router-view v-slot="{ Component }">
    <transition name="fade" mode="out-in">
      <component :is="Component" />
    </transition>
  </router-view>

  <AgentLauncher />
</template>

<style>
.fade-enter-active, .fade-leave-active { transition: opacity .18s ease, transform .18s ease; }
.fade-enter-from { opacity: 0; transform: translateY(6px); }
.fade-leave-to { opacity: 0; }

.nav-user-name {
  font-size: 12px;
  color: var(--text-3);
  text-decoration: none;
  transition: color .2s ease;
}
.nav-user-name:hover { color: var(--gold-4); }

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