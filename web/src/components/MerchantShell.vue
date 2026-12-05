<script setup>
import { computed, ref } from 'vue'
import { useRoute } from 'vue-router'
import { merchantAuth } from '../store/merchantAuth'
import MerchantNotifications from './MerchantNotifications.vue'
import MerchantPassword from './MerchantPassword.vue'

defineProps({ wide: Boolean })

const route = useRoute()
const loggedIn = computed(() => !!merchantAuth.token)
const isOwner = computed(() => merchantAuth.staff?.role === 1)
const passwordVisible = ref(false)

// 保留扁平 links 结构，方便其他分支继续加「订单」等入口；
// ownerOnly 的链接只对店长展示（后端接口还会再校验一次角色）。
const links = [
  { path: '/merchant/profile', label: '门店资料', ownerOnly: true },
  { path: '/merchant/verify', label: '核销台' },
  { path: '/merchant/orders', label: '订单' },
  { path: '/merchant/dashboard', label: '经营数据' },
  { path: '/merchant/settlements', label: '结算', ownerOnly: true },
  { path: '/merchant/products', label: '本店菜品' },
  { path: '/merchant/coupons', label: '券管理' },
  { path: '/merchant/coupon-tasks', label: '定向发券', ownerOnly: true },
  { path: '/merchant/staff', label: '店员', ownerOnly: true }
]
const visibleLinks = computed(() => links.filter((l) => !l.ownerOnly || isOwner.value))

function logout() {
  merchantAuth.logout()
}
</script>

<template>
  <div class="mv-shell">
    <header class="mv-top">
      <div class="mv-brand">
        本地生活<span class="mv-brand-sub">商户工作台</span>
      </div>

      <nav v-if="loggedIn" class="mv-nav">
        <router-link
          v-for="l in visibleLinks"
          :key="l.path"
          :to="l.path"
          class="mv-nav-link"
          :class="{ active: route.path.startsWith(l.path) }"
        >{{ l.label }}</router-link>
      </nav>

      <div v-if="loggedIn && merchantAuth.staff" class="mv-user">
        <span class="mv-merchant">{{ merchantAuth.staff.merchantName }}</span>
        <span class="mv-staff">{{ merchantAuth.staff.name }}</span>
        <MerchantNotifications />
        <button class="btn-ghost btn-sm" @click="passwordVisible = true">修改密码</button>
        <button class="btn-ghost btn-sm" @click="logout">退出</button>
      </div>
    </header>

    <MerchantPassword v-model="passwordVisible" />

    <main class="mv-main" :class="{ wide }">
      <slot />
    </main>
  </div>
</template>

<style scoped>
.mv-shell { min-height: 100vh; display: flex; flex-direction: column; }

.mv-top {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  align-items: center;
  gap: 22px;
  padding: 14px clamp(16px, 4vw, 32px);
  border-bottom: 1px solid var(--line);
  background: rgba(5, 5, 6, .82);
  backdrop-filter: blur(18px) saturate(140%);
}
.mv-brand {
  font-family: var(--font-serif);
  font-size: 16px;
  letter-spacing: .12em;
  white-space: nowrap;
}
.mv-brand-sub {
  margin-left: 10px;
  font-family: var(--font-sans);
  font-size: 11px;
  letter-spacing: .18em;
  color: var(--gold-3);
}
.mv-nav { display: flex; align-items: center; gap: 4px; }
.mv-nav-link {
  padding: 7px 13px;
  border-radius: 999px;
  font-size: 12.5px;
  letter-spacing: .08em;
  color: var(--text-3);
  text-decoration: none;
  transition: color .18s ease, background .18s ease;
}
.mv-nav-link:hover { color: var(--text-1); }
.mv-nav-link.active {
  color: var(--gold-4);
  background: rgba(217, 182, 78, .10);
}
.mv-user { display: flex; align-items: center; gap: 10px; min-width: 0; margin-left: auto; }
.mv-merchant {
  max-width: 30vw;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  color: var(--text-1);
}
.mv-staff { font-size: 11.5px; color: var(--text-3); white-space: nowrap; }

.mv-main {
  flex: 1;
  width: 100%;
  max-width: 720px;
  margin: 0 auto;
  padding: 30px 20px 80px;
}
.mv-main.wide { max-width: 1040px; }

@media (max-width: 640px) {
  .mv-top { gap: 12px; padding: 12px 14px; }
  .mv-brand-sub { display: none; }
  .mv-nav-link { padding: 6px 8px; font-size: 12px; }
  .mv-staff { display: none; }
  .mv-main { padding: 20px 14px 64px; }
}
</style>
