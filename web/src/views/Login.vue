<script setup>
import { ref, onMounted, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import { api } from '../api'
import { auth } from '../store/auth'
import SliderCaptcha from '../components/SliderCaptcha.vue'

const route = useRoute()
const router = useRouter()

const mode = ref(route.query.mode === 'register' ? 'register' : 'login')
const form = ref({ phone: '', password: '', nickname: '' })
const loading = ref(false)

const captchaVisible = ref(false)
const captchaPurpose = ref('sms')   // sms | login
const sliderRef = ref(null)
const passToken = ref('')
const smsCode = ref('')
const countdown = ref(0)
const sending = ref(false)
let timer = null

function openCaptcha(purpose) {
  captchaPurpose.value = purpose
  passToken.value = ''
  captchaVisible.value = true
}

function onSliderPass(token) {
  passToken.value = token
  captchaVisible.value = false
  if (captchaPurpose.value === 'login') {
    submitLogin(token)
  } else {
    doSend()
  }
}

/* ---------------- 短信 ---------------- */

async function requestCode() {
  if (!/^1[3-9]\d{9}$/.test(form.value.phone)) return ElMessage.warning('请输入正确的手机号')
  if (!passToken.value) return openCaptcha('sms')
  await doSend()
}

async function doSend() {
  sending.value = true
  try {
    const res = await api.sendSms({ phone: form.value.phone, passToken: passToken.value })
    if (res && res.mockCode) {
      smsCode.value = res.mockCode
      ElNotification({
        title: '验证码已发送',
        message: '模拟验证码 ' + res.mockCode + '（已自动填入）',
        type: 'success',
        duration: 6000
      })
    } else {
      ElMessage.success('验证码已发送')
    }
    startCountdown(60)
    passToken.value = ''
  } catch (e) {
    // 429 是冷却：服务端没有消费通行证，留着等冷却过去还能继续用；
    // 其它错误说明凭证本身已经失效（过期 / IP 不匹配 / 已被用过），清掉重拖才是对的。
    if (e.code !== 429) passToken.value = ''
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

/* ---------------- 登录 / 注册 ---------------- */

// 演示账号：本地验收数据里的普通用户（seed 只内置 admin，管理员已不能从 C 端进入）。
// 只做「一键填入」，不自动提交，账号密码仍可手工改；界面不展示明文。
const demoAccount = { phone: '13900000001', password: 'admin' }

function fillDemo() {
  mode.value = 'login'
  form.value.phone = demoAccount.phone
  form.value.password = demoAccount.password
}

async function submitLogin(loginPassToken) {
  loading.value = true
  try {
    const payload = { phone: form.value.phone, password: form.value.password }
    if (loginPassToken) payload.passToken = loginPassToken
    const data = await api.login(payload)
    auth.login(data)
    ElMessage.success('欢迎回来')
    router.replace(route.query.redirect || '/merchants')
  } catch (e) {
    // 428：账号异常，要求先过滑块
    if (e.code === 428) openCaptcha('login')
  } finally {
    loading.value = false
  }
}

async function submitRegister() {
  loading.value = true
  try {
    const data = await api.register({
      phone: form.value.phone,
      code: smsCode.value,
      password: form.value.password,
      nickname: form.value.nickname
    })
    auth.login(data)
    ElMessage.success('注册成功')
    router.replace(route.query.redirect || '/merchants')
  } catch (e) {
    passToken.value = ''
  } finally {
    loading.value = false
  }
}

async function submit() {
  if (mode.value === 'register') {
    if (!/^1[3-9]\d{9}$/.test(form.value.phone)) return ElMessage.warning('请输入正确的手机号')
    if (!form.value.password || form.value.password.length < 6) return ElMessage.warning('密码至少 6 位')
    if (!/^\d{6}$/.test(smsCode.value)) return ElMessage.warning('请输入 6 位短信验证码')
    return submitRegister()
  }
  // 登录不做手机号正则与长度限制：调试账号 admin 需要走这里
  if (!form.value.phone.trim()) return ElMessage.warning('请输入账号')
  if (!form.value.password) return ElMessage.warning('请输入密码')
  return submitLogin()
}

watch(mode, () => {
  passToken.value = ''
  smsCode.value = ''
  countdown.value = 0
  clearInterval(timer)
})

onMounted(() => {
  if (route.query.captcha === '1') openCaptcha('sms')
})
</script>

<template>
  <!-- 三端统一登录骨架（.auth-*，见 styles/components.css）：左黑板海报 + 右白表单。
       黑区只留品牌与标题，不写说明段 / 卖点 / 页脚。 -->
  <div class="auth">
    <section class="auth-poster">
      <div class="auth-brand"><i aria-hidden="true"></i>本地生活</div>

      <div class="auth-poster-main">
        <h1 class="auth-title">
          <span class="auth-title-lead">城市里的</span>
          <span class="auth-title-tail"><em>好去处</em></span>
        </h1>
        <p class="auth-sub">一席一店，皆有名堂</p>
      </div>
    </section>

    <section class="auth-panel">
      <div class="auth-card">
        <div class="auth-tabs">
          <button type="button" class="auth-tab" :class="{ on: mode === 'login' }"
                  @click="mode = 'login'">登录</button>
          <button type="button" class="auth-tab" :class="{ on: mode === 'register' }"
                  @click="mode = 'register'">注册</button>
        </div>

        <el-form label-position="top" @submit.prevent="submit">
          <el-form-item label="手机号">
            <el-input v-model="form.phone" :placeholder="mode === 'login' ? '手机号' : '11 位手机号'"
                      maxlength="11" size="large" />
          </el-form-item>

          <el-form-item v-if="mode === 'register'" label="短信验证码">
            <div class="code-row">
              <el-input v-model="smsCode" placeholder="6 位数字" maxlength="6" size="large" style="flex:1" />
              <button type="button" class="btn-ghost code-btn"
                      :disabled="countdown > 0 || sending" @click="requestCode">
                {{ countdown > 0 ? countdown + 's' : sending ? '…' : '获取验证码' }}
              </button>
            </div>
          </el-form-item>

          <el-form-item label="密码">
            <el-input v-model="form.password" type="password" show-password placeholder="至少 6 位"
                      size="large" @keyup.enter="submit" />
          </el-form-item>

          <el-form-item v-if="mode === 'register'" label="昵称（选填）">
            <el-input v-model="form.nickname" placeholder="最多 8 个字" maxlength="8" size="large" />
          </el-form-item>
        </el-form>

        <button type="button" class="btn-primary auth-submit" :disabled="loading"
                data-testid="login-submit" @click="submit">
          {{ loading ? '处理中…' : (mode === 'login' ? '登录' : '注册') }}
        </button>

        <template v-if="mode === 'login'">
          <div class="auth-demo">
            <button type="button" class="btn-ghost btn-sm" @click="fillDemo">填入演示账号</button>
          </div>

          <div class="auth-aux">
            <!-- 商户端是独立登录态：入口直接给到商户工作台，未登录时显示商户登录 -->
            <router-link to="/merchant/verify">商家登录</router-link>
            <router-link to="/admin/login">管理员登录</router-link>
            <router-link to="/reset-password">忘记密码？</router-link>
          </div>
        </template>
      </div>
    </section>

    <el-dialog v-model="captchaVisible" width="min(420px, calc(100vw - 32px))" align-center :show-close="false"
               class="captcha-dialog" :close-on-click-modal="false">
      <div class="cap-head">
        <div>
          <div class="cap-title">安全验证</div>
          <div class="cap-sub">{{ captchaPurpose === 'login' ? '该账号尝试次数过多，请先验证' : '完成拼图以继续' }}</div>
        </div>
        <span class="cap-badge">滑块</span>
      </div>
      <!-- v-if：每次打开都重新挂载，避免上次「已验证」的状态和旧 captchaId 残留 -->
      <SliderCaptcha v-if="captchaVisible" ref="sliderRef" @success="onSliderPass" />
      <div class="cap-foot" @click="captchaVisible = false">取消</div>
    </el-dialog>
  </div>
</template>

<!-- 弹窗被 teleport 到 body，样式不能 scoped -->
<style>
.captcha-dialog {
  padding: 0 !important;
  background: #fff !important;
  border: 2px solid var(--ink);
  border-radius: 0;
  box-shadow: none;
}
.captcha-dialog .el-dialog__header { display: none; }
.captcha-dialog .el-dialog__body { padding: 28px 28px 20px; }
.captcha-dialog .cap-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 20px;
  padding-bottom: 16px;
  border-bottom: 2px solid var(--ink);
}
.captcha-dialog .cap-title { font-family: var(--font-display); font-size: 22px; letter-spacing: .02em; }
.captcha-dialog .cap-sub { margin-top: 4px; font-size: 14px; line-height: 1.7; color: var(--ink-mute); }
.captcha-dialog .cap-badge {
  flex: 0 0 auto;
  padding: 4px 12px;
  border: 1.5px solid var(--ink);
  background: var(--lime);
  font-size: 12px;
  font-weight: 700;
}
.captcha-dialog .cap-foot {
  margin-top: 16px;
  padding-top: 12px;
  border-top: 1px solid var(--line);
  text-align: center;
  font-size: 14px;
  color: var(--ink-soft);
  cursor: pointer;
}
.captcha-dialog .cap-foot:hover { color: var(--ink); box-shadow: inset 0 -2px 0 var(--lime); }
@media (max-width: 430px) {
  .captcha-dialog .el-dialog__body { padding: 20px 20px 16px; }
}
</style>

<style scoped>
/* 卡片头的 tab 用 <button> 实现：共享 .auth-tab 只管字体与下划线，这里抹掉浏览器默认按钮外观。
   上边距与 .auth-card h2 的 14px 对齐，四个登录页的卡片头落在同一高度。 */
.auth-tabs { margin-top: 14px; }
.auth-tab {
  padding: 0 0 7px;
  border: 0;
  border-bottom: 3px solid transparent;
  border-radius: 0;
  background: none;
}
/* 上面重置了 border，激活态的荧光绿下划线要重新指定（scoped 规则和 .auth-tab.on 同权重） */
.auth-tab.on { border-bottom-color: var(--lime); }
/* 演示按钮和卡片左边缘对齐，不与上方主按钮抢宽度 */
.auth-demo .btn-text { padding: 2px 0; }
.auth-submit {
  width: 100%;
  min-height: 48px;
  margin-top: 4px;
  font-size: 16px;
  letter-spacing: .18em;
}
.code-row { display: flex; gap: 8px; width: 100%; }
.code-btn { white-space: nowrap; }

:deep(.el-form-item) { margin-bottom: 18px; }
:deep(.el-form-item__label) {
  padding-bottom: 6px;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.6;
  color: var(--ink-soft);
}
:deep(.el-input__wrapper) { min-height: 46px; padding: 0 12px; }
</style>
