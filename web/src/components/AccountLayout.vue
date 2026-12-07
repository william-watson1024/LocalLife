<script setup>
/**
 * 三端共用的账号页外壳：页头 + 左侧身份卡/纵向 tab/退出 + 右侧内容区。
 * 端之间的差异只通过 identity 插槽与 tabs 内容体现，骨架保持一致。
 */
defineProps({
  title: { type: String, required: true },
  accent: { type: String, default: '' },
  tabs: { type: Array, default: () => [] },
  tab: { type: String, default: '' },
  logoutText: { type: String, default: '退出登录' },
  // 嵌在商户外壳里时不要再套一层 1180 的 .page
  embedded: { type: Boolean, default: false }
})
defineEmits(['update:tab', 'logout'])
</script>

<template>
  <div class="account" :class="{ 'is-embedded': embedded }">
    <header class="account-head">
      <h1 class="account-title">{{ title }}<span v-if="accent" class="accent-text">{{ accent }}</span></h1>
    </header>

    <div class="account-grid">
      <aside class="panel account-side">
        <div class="account-identity">
          <slot name="identity" />
        </div>

        <nav v-if="tabs.length" class="account-nav" aria-label="账号设置">
          <button
            v-for="t in tabs"
            :key="t.key"
            type="button"
            class="account-nav-item"
            :class="{ on: t.key === tab }"
            :aria-current="t.key === tab ? 'page' : undefined"
            @click="$emit('update:tab', t.key)"
          >{{ t.label }}</button>
        </nav>

        <button type="button" class="btn-ghost account-logout" @click="$emit('logout')">
          {{ logoutText }}
        </button>
      </aside>

      <section class="panel account-main">
        <slot :name="tab" />
      </section>
    </div>
  </div>
</template>

<style scoped>
.account { max-width: 1080px; margin: 0 auto; padding: 40px 24px 96px; }
.account.is-embedded { max-width: none; margin: 0; padding: 0; }

.account-head { padding: 8px 0 28px; border-bottom: 2px solid var(--ink); margin-bottom: 28px; }
.account-title {
  margin: 0;
  font-size: clamp(30px, 4.2vw, 44px);
  line-height: 1.12;
  letter-spacing: -.01em;
}

.account-grid {
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 24px;
  align-items: start;
}

.account-side {
  display: flex;
  flex-direction: column;
  padding: 22px;
  gap: 20px;
}

.account-identity { min-width: 0; }

.account-nav { display: flex; flex-direction: column; border-top: 1px solid var(--line); }
.account-nav-item {
  padding: 12px 2px;
  border: 0;
  border-bottom: 1px solid var(--line);
  background: none;
  text-align: left;
  font-family: var(--font-sans);
  font-size: 15px;
  font-weight: 600;
  color: var(--ink-mute);
  cursor: pointer;
  transition: color .16s ease, background .16s ease;
}
.account-nav-item:hover { color: var(--ink); }
.account-nav-item.on {
  color: var(--ink);
  box-shadow: inset 3px 0 0 var(--lime);
  padding-left: 12px;
  background: rgba(217, 255, 74, .16);
}

.account-logout { justify-content: center; margin-top: auto; }

.account-main { padding: 28px; min-height: 320px; }

@media (max-width: 860px) {
  .account { padding: 24px 16px 64px; }
  .account-grid { grid-template-columns: 1fr; }
  .account-nav { flex-direction: row; flex-wrap: wrap; border-top: 0; gap: 8px; }
  .account-nav-item {
    border: 1.5px solid var(--line-2);
    padding: 7px 14px;
    font-size: 14px;
  }
  .account-nav-item.on {
    padding-left: 14px;
    border-color: var(--ink);
    box-shadow: none;
    background: var(--lime);
    color: var(--ink);
  }
  .account-logout { margin-top: 0; }
  .account-main { padding: 20px 16px; }
}
</style>
