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
    <p class="eyebrow">Merchant</p>
    <h1 class="mv-title">商户登录</h1>
    <p class="mv-sub">登录后管理本店优惠券，或为顾客核销到店券。</p>

    <el-form label-position="top" @submit.prevent="submit">
      <el-form-item label="手机号">
        <el-input v-model="form.phone" maxlength="32" size="large" placeholder="商户账号手机号" />
      </el-form-item>
      <el-form-item label="密码">
        <el-input v-model="form.password" type="password" show-password maxlength="32"
                  size="large" placeholder="密码" @keyup.enter="submit" />
      </el-form-item>
    </el-form>

    <button class="btn-gold mv-submit" :disabled="loggingIn" @click="submit">
      {{ loggingIn ? '登录中…' : '登 录' }}
    </button>

    <p class="mv-switch">
      还没有商家账号？<router-link to="/merchant/register">注册</router-link>
    </p>

    <div class="mv-demo-actions">
      <button type="button" class="btn-ghost btn-sm" @click="fillDemo">填入演示账号</button>
    </div>

    <p class="mv-demo">
      演示账号 <b>13800000001–13800000030</b> / <b>merchant123</b><br />
      30 家商家各一个店长
    </p>
  </section>
</template>

<style scoped>
.mv-login { margin-top: 8vh; padding: 32px clamp(22px, 5vw, 36px) 28px; }
.mv-login .el-form { margin-top: 24px; }
.mv-title {
  margin: 14px 0 0;
  font-size: clamp(25px, 5vw, 34px);
  line-height: 1.2;
  letter-spacing: .04em;
}
.mv-sub { margin: 12px 0 26px; font-size: 13px; line-height: 1.9; color: var(--text-2); }
.mv-submit { width: 100%; margin-top: 6px; padding: 13px 22px; }
.mv-switch {
  margin: 16px 0 0;
  font-size: 12px;
  letter-spacing: .04em;
  color: var(--text-3);
  text-align: center;
}
.mv-switch a { margin-left: 2px; color: var(--gold-3); text-decoration: none; }
.mv-switch a:hover { color: var(--gold-4); }
.mv-demo-actions {
  margin: 16px 0 0;
  text-align: center;
}
.mv-demo {
  margin: 12px 0 0;
  font-size: 11.5px;
  line-height: 1.8;
  letter-spacing: .04em;
  color: var(--text-3);
  text-align: center;
}
.mv-demo b { color: var(--gold-4); font-weight: 500; }
</style>
