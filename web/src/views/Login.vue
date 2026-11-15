<script setup>
import { ref, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { auth } from '../store/auth'

const route = useRoute()
const router = useRouter()

const mode = ref(route.query.mode === 'register' ? 'register' : 'login')
const form = ref({ phone: '13800000009', password: '123456', nickname: '' })
const loading = ref(false)

// 验证码相关
const captcha = ref({ id: '', image: '' })
const captchaInput = ref('')
const smsCode = ref('')
const countdown = ref(0)
const sending = ref(false)
let timer = null

async function refreshCaptcha() {
  captchaInput.value = ''
  try {
    const data = await api.captcha()
    captcha.value = { id: data.captchaId, image: data.image }
  } catch (e) {
    /* 已提示 */
  }
}

async function sendCode() {
  if (!/^1[3-9]\d{9}$/.test(form.value.phone)) return ElMessage.warning('请输入正确的手机号')
  if (!captchaInput.value) return ElMessage.warning('请输入图形验证码')

  sending.value = true
  try {
    await api.sendSms({
      phone: form.value.phone,
      captchaId: captcha.value.id,
      captchaCode: captchaInput.value
    })
    ElMessage.success('验证码已发送（模拟，见后端日志）')
    startCountdown(60)
    await refreshCaptcha()
  } catch (e) {
    await refreshCaptcha()
  } finally {
    sending.value = false
  }
}

function startCountdown(sec) {
  countdown.value = sec
  clearInterval(timer)
  timer = setInterval(() => {
    countdown.value -= 1
    if (countdown.value <= 0) clearInterval(timer)
  }, 1000)
}

async function submit() {
  if (!/^1[3-9]\d{9}$/.test(form.value.phone)) return ElMessage.warning('请输入正确的手机号')
  if (!form.value.password || form.value.password.length < 6) return ElMessage.warning('密码至少 6 位')

  if (mode.value === 'register') {
    if (!/^\d{6}$/.test(smsCode.value)) return ElMessage.warning('请输入 6 位短信验证码')
  }

  loading.value = true
  try {
    const data = mode.value === 'login'
      ? await api.login({ phone: form.value.phone, password: form.value.password })
      : await api.register({
          phone: form.value.phone,
          code: smsCode.value,
          password: form.value.password,
          nickname: form.value.nickname
        })
    auth.login(data)
    ElMessage.success(mode.value === 'login' ? '欢迎回来' : '注册成功')
    router.replace(route.query.redirect || '/merchants')
  } catch (e) {
    if (mode.value === 'register') await refreshCaptcha()
  } finally {
    loading.value = false
  }
}

watch(mode, (m) => {
  if (m === 'register') refreshCaptcha()
})

onMounted(() => {
  if (mode.value === 'register') refreshCaptcha()
})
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

          <template v-if="mode === 'register'">
            <el-form-item label="图形验证码">
              <div style="display:flex;gap:10px;width:100%">
                <el-input v-model="captchaInput" placeholder="右侧字符" maxlength="4" size="large" style="flex:1" />
                <img :src="captcha.image" alt="captcha" title="点击刷新" @click="refreshCaptcha"
                     style="height:40px;width:120px;border-radius:8px;cursor:pointer;border:1px solid rgba(196,158,58,.25)" />
              </div>
            </el-form-item>

            <el-form-item label="短信验证码">
              <div style="display:flex;gap:10px;width:100%">
                <el-input v-model="smsCode" placeholder="6 位数字" maxlength="6" size="large" style="flex:1" />
                <button type="button" class="btn-ghost" style="white-space:nowrap"
                        :disabled="countdown > 0 || sending" @click="sendCode">
                  {{ countdown > 0 ? countdown + 's 后重发' : sending ? '发送中…' : '获取验证码' }}
                </button>
              </div>
            </el-form-item>
          </template>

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