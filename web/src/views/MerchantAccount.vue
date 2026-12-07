<script setup>
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import MerchantShell from '../components/MerchantShell.vue'
import AccountLayout from '../components/AccountLayout.vue'
import AccountPasswordForm from '../components/AccountPasswordForm.vue'

const router = useRouter()

const staff = computed(() => merchantAuth.staff || {})
const roleText = computed(() => (Number(staff.value.role) === 1 ? '店长' : '店员'))
const monogram = computed(() => (staff.value.name || '店').slice(0, 1))

const tabs = [
  { key: 'info', label: '账号信息' },
  { key: 'password', label: '修改密码' }
]
const tab = ref('info')

function logout() {
  merchantAuth.logout()
  router.push('/merchant/verify')
}
</script>

<template>
  <MerchantShell wide>
    <AccountLayout
      embedded
      title="账号"
      accent="设置"
      :tabs="tabs"
      v-model:tab="tab"
      @logout="logout"
    >
      <template #identity>
        <div class="acc-id">
          <div class="acc-monogram" aria-hidden="true">{{ monogram }}</div>
          <div class="acc-id-body">
            <h2 class="acc-name">{{ staff.name || '—' }}</h2>
            <p class="acc-meta"><span class="acc-role">{{ roleText }}</span></p>
            <p class="acc-meta">{{ staff.merchantName || '—' }}</p>
          </div>
        </div>
      </template>

      <template #info>
        <div class="acc-panel">
          <h2 class="acc-panel-title">账号信息</h2>
          <el-descriptions :column="1" border>
            <el-descriptions-item label="姓名">{{ staff.name || '—' }}</el-descriptions-item>
            <el-descriptions-item label="角色">{{ roleText }}</el-descriptions-item>
            <el-descriptions-item label="门店">{{ staff.merchantName || '—' }}</el-descriptions-item>
            <el-descriptions-item label="门店编号">
              <span class="acc-num">#{{ staff.merchantId ?? '—' }}</span>
            </el-descriptions-item>
          </el-descriptions>
          <p class="acc-note">姓名和角色由店长或平台维护；密码可以在这里自行修改。</p>
        </div>
      </template>

      <template #password>
        <div class="acc-panel">
          <h2 class="acc-panel-title">修改密码</h2>
          <AccountPasswordForm :submit="merchantApi.changePassword" />
        </div>
      </template>
    </AccountLayout>
  </MerchantShell>
</template>

<style scoped>
.acc-id { display: flex; align-items: center; gap: 16px; }
.acc-monogram {
  display: grid;
  place-items: center;
  flex: 0 0 56px;
  width: 56px;
  height: 56px;
  border: 2px solid var(--ink);
  background: var(--lime);
  font-family: var(--font-display);
  font-size: 24px;
  font-weight: 700;
  color: var(--ink);
}
.acc-id-body { min-width: 0; }
.acc-name { margin: 0; font-size: 22px; line-height: 1.3; overflow-wrap: anywhere; }
.acc-meta { margin: 6px 0 0; font-size: 13px; color: var(--ink-mute); }
.acc-num { color: var(--ink-soft); font-variant-numeric: tabular-nums; }
.acc-role {
  display: inline-block;
  padding: 2px 8px;
  border: 1.5px solid var(--ink);
  font-size: 12px;
  font-weight: 700;
  color: var(--ink);
  background: var(--lime);
}
.acc-panel-title { margin: 0 0 20px; font-size: 20px; }
.acc-note { margin: 18px 0 0; font-size: 13px; line-height: 1.8; color: var(--ink-mute); }
</style>
