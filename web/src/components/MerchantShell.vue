<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { merchantAuth } from '../store/merchantAuth'
import MerchantNotifications from './MerchantNotifications.vue'
import MerchantPassword from './MerchantPassword.vue'

defineProps({ wide: Boolean })

const route = useRoute()
const router = useRouter()
// 没登录时连顶栏都不渲染：登录/注册页自己撑满视口，顶栏品牌不会和登录页品牌重复出现
const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)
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

/* 导航分两层：日常 4 个常驻，配置类收进「更多」。
   宽屏（≥1320）9 个入口本来就放得下一行，保持平铺；窄了一行放不下，
   就把后 5 个收起来，避免折成两行或把后面几项藏进看不到的横向滚动。 */
const PRIMARY_PATHS = ['/merchant/verify', '/merchant/orders', '/merchant/dashboard', '/merchant/coupons']
const primaryLinks = computed(() => visibleLinks.value.filter((l) => PRIMARY_PATHS.includes(l.path)))
const moreLinks = computed(() => visibleLinks.value.filter((l) => !PRIMARY_PATHS.includes(l.path)))

const roomy = ref(true)
let mq = null
function syncRoomy(event) {
  roomy.value = event.matches
}
onMounted(() => {
  if (typeof window === 'undefined' || !window.matchMedia) return
  mq = window.matchMedia('(min-width: 1320px)')
  roomy.value = mq.matches
  mq.addEventListener('change', syncRoomy)
})
onBeforeUnmount(() => {
  if (mq) mq.removeEventListener('change', syncRoomy)
})

/* 店员只有 5 个入口，本来一行就放得下，不要给他一个只有一个条目的「更多」 */
const useMore = computed(() => !roomy.value && visibleLinks.value.length > 5 && moreLinks.value.length > 0)
const moreActive = computed(() => moreLinks.value.some((l) => route.path.startsWith(l.path)))

function goMore(path) {
  if (path && path !== route.path) router.push(path)
}

function onAccount(command) {
  if (command === 'password') passwordVisible.value = true
  else if (command === 'logout') merchantAuth.logout()
}
</script>

<template>
  <div class="mv-shell">
    <!-- 未登录：不渲染顶栏和内容容器，把整屏交给登录 / 注册页 -->
    <template v-if="!loggedIn"><slot /></template>

    <template v-else>
      <!-- 顶栏与 C 端导航同一套语言：墨黑底、白字、荧光绿选中 -->
      <header class="mv-top">
        <router-link to="/merchant/verify" class="mv-brand">
          <span class="mv-brand-dot" aria-hidden="true"></span>
          <span class="mv-brand-name">本地生活</span>
          <span class="mv-brand-sub">商户工作台</span>
        </router-link>

        <nav class="mv-nav" aria-label="商户工作台导航">
          <template v-if="useMore">
            <router-link
              v-for="l in primaryLinks"
              :key="l.path"
              :to="l.path"
              class="mv-nav-link"
              :class="{ active: route.path.startsWith(l.path) }"
            >{{ l.label }}</router-link>

            <el-dropdown trigger="click" placement="bottom-end" popper-class="mv-popper" @command="goMore">
              <button type="button" class="mv-nav-link mv-more" :class="{ active: moreActive }">
                更多<span class="mv-caret" aria-hidden="true">▾</span>
              </button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item
                    v-for="l in moreLinks"
                    :key="l.path"
                    :command="l.path"
                    :class="{ 'is-current': route.path.startsWith(l.path) }"
                  >{{ l.label }}</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>

          <template v-else>
            <router-link
              v-for="l in visibleLinks"
              :key="l.path"
              :to="l.path"
              class="mv-nav-link"
              :class="{ active: route.path.startsWith(l.path) }"
            >{{ l.label }}</router-link>
          </template>
        </nav>

        <div class="mv-user">
          <span class="mv-merchant" :title="merchantAuth.staff.merchantName">
            {{ merchantAuth.staff.merchantName }}
          </span>
          <MerchantNotifications />
          <el-dropdown trigger="click" placement="bottom-end" popper-class="mv-popper" @command="onAccount">
            <button type="button" class="mv-account">
              账号<span class="mv-caret" aria-hidden="true">▾</span>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="password">修改密码</el-dropdown-item>
                <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </header>

      <MerchantPassword v-model="passwordVisible" />

      <main class="mv-main" :class="{ wide }">
        <slot />
      </main>
    </template>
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
  gap: 8px 16px;
  /* 真放不下时整块换行，而不是把入口藏进看不见的横向滚动 */
  flex-wrap: wrap;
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

.mv-nav { display: flex; align-items: center; gap: 4px; min-width: 0; flex-wrap: wrap; }
.mv-nav-link {
  flex: 0 0 auto;
  padding: 8px 12px;
  border-radius: 999px;
  font-family: var(--font-sans);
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
/* 「更多」是按钮，抹掉浏览器默认外观后和导航链接同一套样式 */
.mv-nav .mv-more {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: 0;
  background: transparent;
  cursor: pointer;
}
.mv-nav .mv-more.active { background: var(--lime); }
.mv-nav .mv-more.active .mv-caret { color: var(--ink); }
.mv-caret { font-size: 11px; line-height: 1; color: rgba(255, 255, 255, .55); }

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
/* 黑板上的次级按钮：白描边白字，hover 反成荧光绿 */
.mv-account {
  flex: 0 0 auto;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 8px 12px;
  border: 1.5px solid rgba(255, 255, 255, .55);
  border-radius: 0;
  background: transparent;
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .04em;
  line-height: 1.4;
  color: #fff;
  white-space: nowrap;
  cursor: pointer;
  transition: background .16s ease, border-color .16s ease, color .16s ease;
}
.mv-account:hover { background: var(--lime); border-color: var(--lime); color: var(--ink); }
.mv-account:hover .mv-caret { color: var(--ink); }

.mv-main {
  flex: 1;
  width: 100%;
  max-width: 720px;
  margin: 0 auto;
  padding: 32px 24px 80px;
}
.mv-main.wide { max-width: 1040px; }

/* 一行放不下 4 个常驻入口 + 「更多」时，导航整排让到第二行，别把品牌和账号挤扁 */
@media (max-width: 959px) {
  .mv-top { gap: 8px 12px; padding-top: 10px; padding-bottom: 10px; }
  .mv-nav { order: 3; width: 100%; }
}

@media (max-width: 640px) {
  .mv-top { padding: 8px 16px; min-height: 0; }
  .mv-brand { min-height: 40px; }
  .mv-brand-name { font-size: 17px; }
  .mv-brand-sub { display: none; }
  .mv-nav { gap: 2px; }
  .mv-nav-link { padding: 6px 10px; font-size: 14px; }
  /* 店名让位给铃铛与账号：basis 0 让它留在品牌同一行，再按剩余空间收缩出省略号 */
  .mv-user { flex: 1 1 0; gap: 8px; }
  .mv-merchant { flex: 1 1 auto; min-width: 0; max-width: none; }
  .mv-account { padding: 8px 10px; }
  .mv-main { padding: 24px 16px 64px; }
}
</style>

<!-- 下拉菜单被 teleport 到 body，scoped 样式够不到 -->
<style>
.mv-popper {
  border: 2px solid var(--ink) !important;
  border-radius: 0 !important;
  box-shadow: none !important;
}
.mv-popper .el-dropdown-menu { padding: 6px; }
.mv-popper .el-dropdown-menu__item {
  padding: 8px 14px;
  border-radius: 0;
  font-family: var(--font-sans);
  font-size: 14px;
  font-weight: 600;
  color: var(--text-1);
}
.mv-popper .el-dropdown-menu__item:not(.is-disabled):focus {
  background: var(--lime);
  color: var(--ink);
}
.mv-popper .el-dropdown-menu__item.is-current { background: var(--lime); color: var(--ink); }
.mv-popper .el-dropdown-menu__item--divided { border-top-color: var(--line-2); }
</style>
