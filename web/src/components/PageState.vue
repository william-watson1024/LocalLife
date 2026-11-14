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
  <div v-else-if="empty" style="padding:64px 0;text-align:center">
    <div style="font-size:34px;opacity:.35">◇</div>
    <p style="margin-top:14px;color:var(--text-3);letter-spacing:.16em;font-size:12px">{{ emptyText }}</p>
  </div>
  <slot v-else />
</template>