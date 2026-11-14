<script setup>
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { auth } from '../store/auth'

const route = useRoute()
const router = useRouter()

const mode = ref('login')
const form = ref({ phone: '13800000009', password: '123456', nickname: '' })
const loading = ref(false)

async function submit() {
  if (!/^1[3-9]\d{9}$/.test(form.value.phone)) return ElMessage.warning('请输入正确的手机号')
  if (!form.value.password || form.value.password.length < 6) return ElMessage.warning('密码至少 6 位')

  loading.value = true
  try {
    const data = mode.value === 'login'
      ? await api.login({ phone: form.value.phone, password: form.value.password })
      : await api.register(form.value)
    auth.login(data)
    ElMessage.success(mode.value === 'login' ? '欢迎回来' : '注册成功')
    router.replace(route.query.redirect || '/merchants')
  } catch (e) {
    /* 提示已在 api 层处理 */
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-screen">
    <section class="login-visual">
      <div class="ornament"></div>
      <div class="ornament ornament-sm"></div>

      <div class="login-copy">
        <p class="eyebrow">Est. 2026 · Curated Local Life</p>
        <h1 class="login-quote">
          城市里的<br />
          <span class="gold-text">好去处</span>
        </h1>
        <div class="rule"></div>
        <p class="login-note">
          甄选本地餐饮、咖啡与聚会之所。<br />
          领券、下单、核销，一条链路走完。
        </p>

        <ul class="login-points">
          <li><span class="dot"></span>明码标价，库存实时</li>
          <li><span class="dot"></span>优惠直抵，结算自动核销</li>
          <li><span class="dot"></span>每一笔订单全程留痕</li>
        </ul>
      </div>
    </section>

    <section class="login-form">
      <div class="login-card">
        <div class="login-tabs">
          <div class="login-tab" :class="{ on: mode === 'login' }" @click="mode = 'login'">登录</div>
          <div class="login-tab" :class="{ on: mode === 'register' }" @click="mode = 'register'">注册</div>
        </div>

        <el-form label-position="top" @submit.prevent="submit">
          <el-form-item label="手机号">
            <el-input v-model="form.phone" placeholder="11 位手机号" maxlength="11" size="large" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input v-model="form.password" type="password" show-password placeholder="至少 6 位"
                      size="large" @keyup.enter="submit" />
          </el-form-item>
          <el-form-item v-if="mode === 'register'" label="昵称（选填）">
            <el-input v-model="form.nickname" placeholder="怎么称呼你" maxlength="16" size="large" />
          </el-form-item>
        </el-form>

        <button class="btn-gold" style="width:100%;margin-top:10px;padding:13px 22px" :disabled="loading" @click="submit">
          {{ loading ? '处理中…' : (mode === 'login' ? '进 入' : '注 册') }}
        </button>

        <p class="dim" style="text-align:center;margin-top:26px;letter-spacing:.16em">
          体验账号 · 13800000009 · 123456
        </p>
      </div>
    </section>
  </div>
</template>