<script setup>
defineProps({
  active: { type: Boolean, default: false },
  busy: { type: Boolean, default: false },
  label: { type: Boolean, default: false }
})
defineEmits(['toggle'])
</script>

<template>
  <button
    type="button"
    class="fav-btn"
    :class="{ 'is-active': active, 'has-label': label }"
    :disabled="busy"
    :aria-pressed="active"
    :aria-label="active ? '取消收藏' : '收藏'"
    :title="active ? '取消收藏' : '收藏'"
    @click.stop="$emit('toggle')"
  >
    <span class="fav-heart">{{ active ? '♥' : '♡' }}</span>
    <span v-if="label" class="fav-label">{{ active ? '已收藏' : '收藏' }}</span>
  </button>
</template>

<style scoped>
/* 方角贴纸按钮：白底黑描边；收藏后翻成荧光绿，不用圆角和柔光 */
.fav-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  width: 36px;
  height: 36px;
  padding: 0;
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--ink-1);
  color: var(--ink);
  font-size: 14px;
  letter-spacing: .02em;
  cursor: pointer;
  transition: background .16s ease, color .16s ease;
}
.fav-btn:hover {
  background: var(--lime);
  color: var(--ink);
}
.fav-btn.is-active {
  background: var(--lime);
  border-color: var(--ink);
  color: var(--ink);
}
.fav-btn.is-active:hover {
  background: var(--ink);
  color: var(--lime);
}
.fav-btn:disabled {
  opacity: .4;
  cursor: wait;
}
.fav-btn.has-label {
  width: auto;
  height: auto;
  padding: 8px 16px;
  border-radius: 0;
  font-size: 14px;
  font-weight: 600;
}
.fav-heart {
  font-size: 16px;
  line-height: 1;
}
.fav-btn.is-active .fav-heart { color: inherit; }
</style>
