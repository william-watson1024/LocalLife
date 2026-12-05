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
.fav-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  width: 34px;
  height: 34px;
  padding: 0;
  border-radius: 50%;
  border: 1px solid var(--line-2);
  background: rgba(5, 5, 6, .62);
  color: var(--text-2);
  font-size: 13px;
  letter-spacing: .06em;
  cursor: pointer;
  backdrop-filter: blur(6px);
  transition: color .2s ease, border-color .2s ease, background .2s ease, transform .2s ease;
}
.fav-btn:hover {
  color: var(--gold-4);
  border-color: var(--gold-3);
  transform: translateY(-1px);
}
.fav-btn.is-active {
  color: var(--gold-4);
  border-color: var(--gold-3);
  background: rgba(201, 162, 39, .14);
}
.fav-btn:disabled {
  opacity: .55;
  cursor: wait;
  transform: none;
}
.fav-btn.has-label {
  width: auto;
  height: auto;
  padding: 8px 16px;
  border-radius: 999px;
}
.fav-heart {
  font-size: 16px;
  line-height: 1;
}
.fav-btn.is-active .fav-heart {
  color: var(--gold-4);
  text-shadow: 0 0 14px rgba(217, 182, 78, .5);
}
</style>
