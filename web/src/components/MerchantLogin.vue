<script setup>
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'

const emit = defineEmits(['success'])

// 演示账号：seed 内置 30 个店长账号，13800000001 是商家 1 蜀九香的店长。
// 只在内存里给「填入演示账号」用；界面上不再明文展示账号密码（明文见 docs/900-测试方案）。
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
  <!-- 三端统一登录骨架：左黑板海报 + 右白表单，差异只在文案 -->
  <section class="auth">
    <aside class="auth-poster">
      <div class="auth-brand"><i aria-hidden="true"></i>本地生活</div>
      <div class="auth-poster-main">
        <h1 class="auth-title">
          <span class="auth-title-lead">本店经营</span>
          <span class="auth-title-tail"><em>商户工作台</em></span>
        </h1>
        <p class="auth-sub">好店，值得被更多人找到</p>
      </div>
    </aside>

    <section class="auth-panel">
      <div class="auth-card">
        <h2>商户登录</h2>

        <el-form label-position="top" @submit.prevent="submit">
          <el-form-item label="手机号">
            <el-input v-model="form.phone" maxlength="32" size="large" placeholder="商户账号手机号" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input v-model="form.password" type="password" show-password maxlength="32"
                      size="large" placeholder="密码" @keyup.enter="submit" />
          </el-form-item>
        </el-form>

        <button type="button" class="btn-primary auth-submit" :disabled="loggingIn"
                data-testid="merchant-login-submit" @click="submit">
          {{ loggingIn ? '登录中…' : '登录' }}
        </button>

        <div class="auth-aux">
          <router-link to="/merchant/register">注册</router-link>
          <router-link to="/merchants">返回用户端</router-link>
        </div>

        <div class="auth-demo">
          <button type="button" class="btn-ghost btn-sm" @click="fillDemo">填入演示账号</button>
        </div>
      </div>
    </section>
  </section>
</template>

<style scoped>
.auth-submit {
  width: 100%;
  margin-top: 4px;
  padding: 15px 24px;
  font-size: 16px;
  letter-spacing: .12em;
}
.auth-card :deep(.el-form-item) { margin-bottom: 18px; }
.auth-card :deep(.el-form-item__label) {
  padding-bottom: 6px;
  font-size: 14px;
  font-weight: 700;
  line-height: 1.5;
  color: var(--ink);
}
.auth-card :deep(.el-input__inner) { font-size: 15px; }
</style>
