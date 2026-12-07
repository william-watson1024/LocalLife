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
}
/* ◇ 字符实际只有 12px 左右且随字体变形，改用真正的菱形，和品牌标记同一形状 */
.empty-mark {
  display: block;
  width: 17px;
  height: 17px;
  margin: 0 auto;
  transform: rotate(45deg);
  border: 1px solid var(--gold-3);
  background: rgba(217, 182, 78, .10);
  box-shadow: 0 0 22px rgba(217, 182, 78, .14);
  opacity: .75;
}
.empty-text {
  margin: 18px 0 0;
  color: var(--text-3);
  letter-spacing: .16em;
  font-size: 12px;
}
</style>