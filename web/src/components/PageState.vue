<script setup>
defineProps({
  loading: { type: Boolean, default: false },
  empty: { type: Boolean, default: false },
  emptyText: { type: String, default: '暂无数据' }
})
</script>

<template>
  <div v-if="loading">
    <el-skeleton :rows="4" animated />
  </div>
  <el-empty v-else-if="empty" :description="emptyText" />
  <slot v-else />
</template>