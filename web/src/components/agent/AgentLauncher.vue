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

onMounted(() => window.addEventListener('ll:open-agent', onOpenAgent))
onBeforeUnmount(() => window.removeEventListener('ll:open-agent', onOpenAgent))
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
      <el-icon :size="22"><ChatDotRound /></el-icon>
      <span class="agent-fab-text">助手</span>
    </button>

    <AgentDrawer v-model="open" />
  </div>
</template>

<style scoped>
.agent-fab {
  position: fixed;
  right: 24px;
  bottom: calc(24px + env(safe-area-inset-bottom));
  z-index: 1500;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 52px;
  padding: 0 20px 0 17px;
  border: 1px solid rgba(240, 217, 139, .55);
  border-radius: 999px;
  color: #241c05;
  background: linear-gradient(135deg, var(--gold-2), var(--gold-4) 48%, var(--gold-2));
  box-shadow: 0 10px 30px rgba(0, 0, 0, .55), 0 0 0 1px rgba(217, 182, 78, .14),
              inset 0 1px 0 rgba(255, 255, 255, .45);
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: 600;
  letter-spacing: .14em;
  cursor: pointer;
  transition: transform .2s ease, box-shadow .2s ease, filter .2s ease;
}
.agent-fab::after {
  content: "";
  position: absolute;
  inset: -5px;
  border-radius: inherit;
  border: 1px solid rgba(217, 182, 78, .22);
  pointer-events: none;
}
.agent-fab:hover {
  transform: translateY(-2px);
  filter: brightness(1.05);
  box-shadow: 0 16px 40px rgba(0, 0, 0, .62), 0 0 24px rgba(217, 182, 78, .22);
}
.agent-fab:active { transform: translateY(0); }
.agent-fab-text { line-height: 1; }

/* 1024/1280 这类窄桌面下，带文字的胶囊会压住右下角的内容（价格、按钮、输入框右端），
   提前收成圆形图标；1440 以上保留带文字的版本。 */
@media (max-width: 1100px) {
  .agent-fab {
    right: 16px;
    bottom: calc(18px + env(safe-area-inset-bottom));
    width: 52px;
    padding: 0;
    justify-content: center;
  }
  .agent-fab-text { display: none; }
}
</style>
