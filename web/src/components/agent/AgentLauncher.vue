<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ChatDotRound } from '@element-plus/icons-vue'
import { auth } from '../../store/auth'
import AgentDrawer from './AgentDrawer.vue'

const route = useRoute()
const router = useRouter()
const open = ref(false)

// 登录页和商户核销台不显示；其他 C 端页面都保留入口。
const available = computed(() => route.path !== '/login' && !route.meta.merchant && !!auth.token)

// 给页面让出右侧安全区：只有 C 端页面挂上 body.has-agent 才会生效，
// 管理端不渲染本组件，商户端 available 为 false，都不会加这个类。
function syncBodyClass() {
  if (typeof document === 'undefined') return
  document.body.classList.toggle('has-agent', available.value)
}

watch(available, syncBodyClass, { immediate: true })

function launch() {
  if (!auth.token) {
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  open.value = true
}

// 切到不显示助手的页面时先收起来，避免抽屉压在登录页上。
watch(available, (ok) => {
  if (!ok) open.value = false
})

// 页面里的「联系客服」用浏览器自定义事件唤起全局助手：
// 不在页面里复制登录跳转逻辑，没登录时仍由 launch() 统一处理。
function onOpenAgent() {
  launch()
}

onMounted(() => {
  syncBodyClass()
  window.addEventListener('ll:open-agent', onOpenAgent)
})
onBeforeUnmount(() => {
  window.removeEventListener('ll:open-agent', onOpenAgent)
  document.body.classList.remove('has-agent')
})
</script>

<template>
  <div v-if="available" class="agent-launcher">
    <button
      type="button"
      class="agent-fab"
      aria-label="打开本地生活助手"
      title="本地生活助手"
      @click="launch"
    >
      <span class="agent-fab-icon">
        <el-icon :size="15"><ChatDotRound /></el-icon>
      </span>
      <span class="agent-fab-text">助手</span>
    </button>

    <AgentDrawer v-model="open" />
  </div>
</template>

<style scoped>
/* 贴右边竖排小标签：只占 34px，落在页面 24px 外边距上，不会压住卡片里的按钮和价格 */
.agent-fab {
  position: fixed;
  right: 0;
  bottom: 112px;
  z-index: 1500;
  width: 34px;
  min-height: 112px;
  display: inline-flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 12px 0;
  border: 2px solid var(--ink);
  border-right: 0;
  border-radius: 0;
  color: #fff;
  background: var(--ink);
  font-family: var(--font-sans);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .18em;
  cursor: pointer;
  transition: background .16s ease, color .16s ease;
}
.agent-fab-icon {
  width: 20px;
  height: 20px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--ink);
  background: var(--lime);
  transition: background .16s ease, color .16s ease;
}
.agent-fab-text {
  writing-mode: vertical-rl;
  text-orientation: upright;
  line-height: 1;
  padding-top: 2px;
}
.agent-fab:hover {
  background: var(--lime);
  color: var(--ink);
}
.agent-fab:hover .agent-fab-icon {
  background: var(--ink);
  color: var(--lime);
}
.agent-fab:active { transform: translateY(1px); }

@media (max-width: 640px) {
  /* 手机上竖标签视觉太重：收成贴右下的 44px 方块，只留图标 */
  .agent-fab {
    bottom: calc(16px + env(safe-area-inset-bottom));
    width: 44px;
    height: 44px;
    min-height: 44px;
    padding: 0;
    gap: 0;
    justify-content: center;
  }
  .agent-fab-icon {
    width: 24px;
    height: 24px;
  }
  .agent-fab-text { display: none; }
}
</style>
