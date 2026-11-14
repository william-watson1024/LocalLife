<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { auth } from './store/auth'

const route = useRoute()
const router = useRouter()
const showNav = computed(() => route.path !== '/login')

function logout() {
  auth.logout()
  router.push('/login')
}
</script>

<template>
  <el-container>
    <el-header v-if="showNav" height="56px" style="background:#fff;border-bottom:1px solid #ebeef5">
      <div style="max-width:1100px;margin:0 auto;height:56px;display:flex;align-items:center;justify-content:space-between">
        <div style="display:flex;align-items:center;gap:24px">
          <router-link to="/merchants" style="font-size:17px;font-weight:700;color:#303133;text-decoration:none">
            本地生活
          </router-link>
          <el-menu mode="horizontal" :ellipsis="false" :default-active="route.path" router style="border-bottom:none">
            <el-menu-item index="/merchants">商家</el-menu-item>
            <el-menu-item index="/products">套餐</el-menu-item>
            <el-menu-item index="/coupons">优惠券</el-menu-item>
            <el-menu-item index="/orders">我的订单</el-menu-item>
          </el-menu>
        </div>
        <div style="display:flex;align-items:center;gap:12px">
          <span class="muted">{{ auth.user?.nickname || '' }}</span>
          <el-button text @click="logout">退出</el-button>
        </div>
      </div>
    </el-header>
    <el-main style="padding:0">
      <router-view v-slot="{ Component }">
        <component :is="Component" />
      </router-view>
    </el-main>
  </el-container>
</template>