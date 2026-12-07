<script setup>
defineProps({
  loading: { type: Boolean, default: false },
  empty: { type: Boolean, default: false },
  emptyText: { type: String, default: '暂无数据' }
})
</script>

<template>
  <div v-if="loading" class="panel" style="padding:28px">
    <el-skeleton :rows="4" animated />
  </div>
  <!-- 空状态也用 panel 承托，和列表/表格页保持同一种卡片语言，不要悬空在背景上 -->
  <div v-else-if="empty" class="panel empty-panel">
    <span class="empty-mark" aria-hidden="true"></span>
    <p class="empty-text">{{ emptyText }}</p>
  </div>
  <slot v-else />
</template>

<style scoped>
.empty-panel {
  padding: 56px 24px;
  text-align: center;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
/* 荧光绿方块小标记：和海报里的贴纸同一种语言，不再用柔光 */
.empty-mark {
  display: block;
  width: 16px;
  height: 16px;
  margin: 0 auto;
  transform: rotate(45deg);
  border: 2px solid var(--ink);
  background: var(--lime);
}
.empty-text {
  margin: 16px 0 0;
  color: var(--ink-mute);
  font-size: 14px;
  line-height: 1.75;
  letter-spacing: .02em;
}
</style>