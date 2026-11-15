<script setup>
import { ref, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { auth } from '../store/auth'
import SliderCaptcha from '../components/SliderCaptcha.vue'

const route = useRoute()
const router = useRouter()

const mode = ref(route.query.mode === 'register' ? 'register' : 'login')
const form = ref({ phone: '13800000009', password: '123456', nickname: '' })
const loading = ref(false)

const sliderRef = ref(null)
const passToken = ref('')
const smsCode = ref('')
const mockCode = ref('')
const countdown = ref(0)
const sending = ref(false)
let timer = null

function onSliderPass(token) {
  passToken.value = token
  ElMessage.success('验证通过，可以获取验证码了')
}

async function sendCode() {
  if (!/^1[3-9]\d{9}$/.test(form.value.phone)) return ElMessage.warning('请输入正确的手机号')
  if (!passToken.value) return ElMessage.warning('请先完成滑块验证')

  sending.value = true
  try {
    const res = await api.sendSms({ phone: form.value.phone, passToken: passToken.value })
    if (res && res.mockCode) {
      mockCode.value = res.mockCode
      smsCode.value = res.mockCode          // 演示环境自动填入
      ElMessage.success('验证码已发送（演示环境已自动填入）')
    } else {
      ElMessage.success('验证码已发送')
    }
    startCountdown(60)
    passToken.value = ''
    sliderRef.value?.reset()
  } catch (e) {
    passToken.value = ''
    sliderRef.value?.reset()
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
  if (mode.value === 'register' && !/^\d{6}$/.test(smsCode.value)) {
    return ElMessage.warning('请输入 6 位短信验证码')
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
    passToken.value = ''
    sliderRef.value?.reset()
  } finally {
    loading.value = false
  }
}

watch(mode, (m) => {
  if (m === 'register') sliderRef.value?.reset()
})

onMounted(() => {
  if (mode.value === 'register') sliderRef.value?.reset()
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
            <el-form-item label="安全验证">
              <SliderCaptcha ref="sliderRef" @success="onSliderPass" />
            </el-form-item>

            <el-form-item label="短信验证码">
              <div style="display:flex;gap:10px;width:100%">
                <el-input v-model="smsCode" placeholder="6 位数字" maxlength="6" size="large" style="flex:1" />
                <button type="button" class="btn-ghost" style="white-space:nowrap"
                        :disabled="countdown > 0 || sending" @click="sendCode">
                  {{ countdown > 0 ? countdown + 's 后重发' : sending ? '发送中…' : '获取验证码' }}
                </button>
              </div>
              <div v-if="mockCode" class="mock-code">
                模拟验证码 <b>{{ mockCode }}</b> · 已自动填入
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

<style scoped>
.mock-code {
  margin-top: 8px;
  font-size: 12px;
  letter-spacing: .06em;
  color: #f0d98b;
  background: rgba(217, 182, 78, .1);
  border: 1px solid rgba(217, 182, 78, .3);
  border-radius: 8px;
  padding: 6px 10px;
}
.mock-code b { font-size: 14px; letter-spacing: .18em; }
</style>