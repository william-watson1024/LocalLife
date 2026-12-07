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
    <!-- 顶栏与 C 端导航同一套语言：墨黑底、白字、荧光绿选中 pill -->
    <header class="mv-top">
      <router-link to="/merchant/verify" class="mv-brand">
        <span class="mv-brand-dot" aria-hidden="true"></span>
        <span class="mv-brand-name">本地生活</span>
        <span class="mv-brand-sub">商户工作台</span>
      </router-link>

      <nav v-if="loggedIn" class="mv-nav" aria-label="商户工作台导航">
        <router-link
          v-for="l in visibleLinks"
          :key="l.path"
          :to="l.path"
          class="mv-nav-link"
          :class="{ active: route.path.startsWith(l.path) }"
        >{{ l.label }}</router-link>
      </nav>

      <div v-if="loggedIn && merchantAuth.staff" class="mv-user">
        <span class="mv-merchant" :title="merchantAuth.staff.merchantName">
          {{ merchantAuth.staff.merchantName }}
        </span>
        <span class="mv-staff">{{ merchantAuth.staff.name }}</span>
        <MerchantNotifications />
        <button type="button" class="btn-ghost btn-sm" @click="passwordVisible = true">修改密码</button>
        <button type="button" class="btn-ghost btn-sm" @click="logout">退出</button>
      </div>
    </header>

    <MerchantPassword v-model="passwordVisible" />

    <main class="mv-main" :class="{ wide }">
      <slot />
    </main>
  </div>
</template>

<style scoped>
.mv-shell {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  background: var(--ink-1);
}

/* ---------- 顶栏：黑板 ---------- */
.mv-top {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 0 clamp(16px, 2.4vw, 32px);
  min-height: 76px;
  background: var(--ink);
  border-bottom: 2px solid var(--ink);
}
/* 黑板上的键盘焦点用荧光绿，全局的黑色描边在墨底上看不见 */
.mv-top :focus-visible { outline: 3px solid var(--lime); outline-offset: 2px; }

.mv-brand {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 0 0 auto;
  text-decoration: none;
}
.mv-brand-dot {
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: var(--lime);
}
.mv-brand-name {
  font-family: var(--font-sans);
  font-size: 19px;
  font-weight: 800;
  letter-spacing: -.02em;
  line-height: 1;
  color: #fff;
  white-space: nowrap;
}
.mv-brand-sub {
  padding: 2px 8px;
  border: 1px solid rgba(255, 255, 255, .4);
  font-size: 12px;
  line-height: 1.5;
  letter-spacing: .08em;
  color: rgba(255, 255, 255, .8);
  white-space: nowrap;
}

.mv-nav { display: flex; align-items: center; gap: 4px; min-width: 0; flex: 0 0 auto; }
.mv-nav-link {
  flex: 0 0 auto;
  padding: 8px 12px;
  border-radius: 999px;
  font-size: 14px;
  font-weight: 600;
  letter-spacing: .02em;
  line-height: 1.4;
  color: rgba(255, 255, 255, .72);
  text-decoration: none;
  /* 中文没有空格，不给 nowrap 时链接会被逐字折断成「核/销/台」竖排 */
  white-space: nowrap;
  transition: color .16s ease, background .16s ease;
}
.mv-nav-link:hover { color: #fff; background: rgba(255, 255, 255, .1); }
.mv-nav-link.active { color: var(--ink); background: var(--lime); }

.mv-user {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  margin-left: auto;
}
.mv-merchant {
  max-width: 180px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 600;
  color: #fff;
}
.mv-staff { font-size: 12px; color: rgba(255, 255, 255, .62); white-space: nowrap; }
/* 黑板上的次按钮：白描边白字，hover 反成荧光绿 */
.mv-user .btn-ghost {
  border-color: rgba(255, 255, 255, .55);
  color: #fff;
}
.mv-user .btn-ghost:hover { background: var(--lime); border-color: var(--lime); color: var(--ink); }
/* 店名很长时只让店名收缩，按钮保持原宽，否则「修改密码」会被压成两行 */
.mv-user .btn-sm { flex: 0 0 auto; white-space: nowrap; padding: 8px 12px; font-size: 13px; }

.mv-main {
  flex: 1;
  width: 100%;
  max-width: 720px;
  margin: 0 auto;
  padding: 32px 24px 80px;
}
.mv-main.wide { max-width: 1040px; }

/* 9 个入口 + 店名 + 账号操作一行放不下时（约 1320px 以下）：
   导航折到第二行横向滚动，别让它把店名和按钮一起挤扁、把整页撑出横向滚动条 */
@media (max-width: 1319px) {
  .mv-top {
    flex-wrap: wrap;
    gap: 8px 16px;
    padding-top: 12px;
    padding-bottom: 8px;
  }
  .mv-top .mv-brand { min-height: 40px; }
  .mv-nav {
    order: 3;
    width: 100%;
    overflow-x: auto;
    overflow-y: hidden;
    scrollbar-width: none;
  }
  .mv-nav::-webkit-scrollbar { display: none; }
}

/* 店长身份在这一档让位给店名与账号按钮，避免顶栏一行挤成三截 */
@media (max-width: 1499px) {
  .mv-staff { display: none; }
}

@media (max-width: 640px) {
  .mv-top { gap: 8px 12px; padding: 8px 16px; min-height: 0; }
  .mv-brand { gap: 8px; min-height: 40px; }
  .mv-brand-name { font-size: 17px; }
  .mv-brand-sub { display: none; }
  .mv-nav-link { padding: 6px 12px; font-size: 14px; }
  /* 店名让位给右侧按钮：basis 0 让它留在品牌同一行，再按剩余空间收缩出省略号 */
  .mv-user { flex: 1 1 0; gap: 8px; }
  .mv-merchant { flex: 1 1 auto; min-width: 0; max-width: none; }
  .mv-user .btn-sm { padding: 8px 10px; }
  .mv-main { padding: 24px 16px 64px; }
}
</style>
