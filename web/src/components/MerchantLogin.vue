<script setup>
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'

const emit = defineEmits(['success'])

// 演示账号：seed 内置 30 个店长账号，13800000001 是商家 1 蜀九香的店长。
// 一键填入，不自动提交。
const demoAccount = { phone: '13800000001', password: 'merchant123' }

const form = ref({ phone: '', password: '' })
const loggingIn = ref(false)

function fillDemo() {
  form.value.phone = demoAccount.phone
  form.value.password = demoAccount.password
}

async function submit() {
  if (loggingIn.value) return
  const phone = form.value.phone.trim()
  if (!phone) return ElMessage.warning('请输入手机号')
  if (!form.value.password) return ElMessage.warning('请输入密码')

  loggingIn.value = true
  try {
    const data = await merchantApi.login({ phone, password: form.value.password })
    merchantAuth.login(data)
    form.value.password = ''
    ElMessage.success('登录成功')
    emit('success')
  } catch { /* 已提示 */ } finally {
    loggingIn.value = false
  }
}
</script>

<template>
  <section class="mv-login panel">
    <!-- 黑底标题块：和 C 端头图同一块「黑板」，登录页不再是一张飘着的灰卡 -->
    <header class="mv-login-head">
      <p class="eyebrow">商户入口</p>
      <h1 class="mv-login-title">商户登录</h1>
      <p class="mv-login-sub">登录后管理本店优惠券，或为顾客核销到店券。</p>
    </header>

    <div class="mv-login-body">
      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="手机号">
          <el-input v-model="form.phone" maxlength="32" size="large" placeholder="商户账号手机号" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="form.password" type="password" show-password maxlength="32"
                    size="large" placeholder="密码" @keyup.enter="submit" />
        </el-form-item>
      </el-form>

      <button type="button" class="btn-primary mv-submit" :disabled="loggingIn" @click="submit">
        {{ loggingIn ? '登录中…' : '登录' }}
      </button>

      <p class="mv-switch">
        还没有商家账号？<router-link to="/merchant/register">注册</router-link>
      </p>

      <section class="mv-demo">
        <div class="mv-demo-head">
          <span class="mv-demo-tag">演示账号</span>
          <button type="button" class="btn-ghost btn-sm" @click="fillDemo">填入演示账号</button>
        </div>
        <dl class="mv-demo-rows">
          <div>
            <dt>手机号</dt>
            <dd>13800000001 – 13800000030</dd>
          </div>
          <div>
            <dt>密码</dt>
            <dd>merchant123</dd>
          </div>
        </dl>
        <p class="mv-demo-note">30 个店长账号，可直接体验核销与订单。</p>
      </section>
    </div>
  </section>
</template>

<style scoped>
.mv-login {
  max-width: 520px;
  margin: 48px auto 0;
  overflow: hidden;
}

/* ---------- 黑底标题块 ---------- */
.mv-login-head {
  padding: 32px clamp(24px, 6vw, 40px) 28px;
  background: var(--ink);
  color: #fff;
}
.mv-login-title {
  margin: 16px 0 0;
  font-size: clamp(30px, 5vw, 38px);
  line-height: 1.2;
  letter-spacing: .02em;
  color: #fff;
}
.mv-login-sub {
  margin: 12px 0 0;
  font-size: 14px;
  line-height: 1.8;
  color: rgba(255, 255, 255, .72);
}

/* ---------- 表单 ---------- */
.mv-login-body { padding: 28px 32px 32px; }
.mv-login :deep(.el-form-item) { margin-bottom: 20px; }
.mv-login :deep(.el-form-item__label) {
  padding-bottom: 8px;
  font-size: 14px;
  font-weight: 700;
  line-height: 1.5;
  color: var(--ink);
}
.mv-login :deep(.el-input__wrapper) {
  min-height: 48px;
  box-shadow: inset 0 0 0 2px var(--ink) !important;
}
.mv-login :deep(.el-input__wrapper.is-focus) {
  box-shadow: inset 0 0 0 2px var(--ink), 0 0 0 3px var(--lime) !important;
}
.mv-login :deep(.el-input__inner) { font-size: 16px; }

.mv-submit {
  width: 100%;
  margin-top: 4px;
  padding: 15px 24px;
  font-size: 16px;
  font-weight: 700;
  letter-spacing: .12em;
}

.mv-switch {
  margin: 16px 0 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
  text-align: center;
}
.mv-switch a {
  margin-left: 4px;
  font-weight: 700;
  color: var(--ink);
  text-decoration: none;
  border-bottom: 2px solid var(--lime);
}
.mv-switch a:hover { background: var(--lime); }

/* ---------- 演示账号：黑贴纸 + 灰块 ---------- */
.mv-demo {
  margin-top: 24px;
  padding: 16px;
  border: 1.5px solid var(--line-2);
  background: var(--ink-3);
}
.mv-demo-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.mv-demo-tag {
  padding: 2px 8px;
  background: var(--ink);
  color: #fff;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .12em;
  line-height: 1.6;
}
.mv-demo-rows { margin: 12px 0 0; }
.mv-demo-rows > div {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 4px 0;
}
.mv-demo-rows dt {
  flex: 0 0 56px;
  font-size: 12px;
  letter-spacing: .08em;
  color: var(--ink-mute);
}
.mv-demo-rows dd {
  margin: 0;
  min-width: 0;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.7;
  color: var(--ink);
  font-variant-numeric: tabular-nums;
  word-break: break-word;
}
.mv-demo-note {
  margin: 8px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--ink-mute);
}

@media (max-width: 640px) {
  .mv-login { margin-top: 24px; }
  .mv-login-head { padding: 24px 24px 20px; }
  .mv-login-body { padding: 24px 20px 24px; }
  .mv-demo-head { align-items: flex-start; }
}
</style>
