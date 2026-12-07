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
// 只做「一键填入」，不自动提交，账号密码仍可手工改。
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
  <div class="login-screen">
    <section class="login-visual">
      <div class="login-copy">
        <p class="eyebrow">本地生活 · 会员入口</p>
        <h1 class="login-quote">
          城市里的<br />
          <span class="accent-text">好去处</span>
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
      <p class="login-foot">本地生活 · 城市食单　第 37 期</p>
    </section>

    <section class="login-form">
      <div class="login-card">
        <div class="login-tabs">
          <button type="button" class="login-tab" :class="{ on: mode === 'login' }"
                  @click="mode = 'login'">登录</button>
          <button type="button" class="login-tab" :class="{ on: mode === 'register' }"
                  @click="mode = 'register'">注册</button>
        </div>

        <el-form label-position="top" @submit.prevent="submit">
          <el-form-item label="手机号">
            <el-input v-model="form.phone" :placeholder="mode === 'login' ? '手机号 / 调试账号' : '11 位手机号'"
                      maxlength="11" size="large" />
          </el-form-item>

          <el-form-item v-if="mode === 'register'" label="短信验证码">
            <div class="login-code-row">
              <el-input v-model="smsCode" placeholder="6 位数字" maxlength="6" size="large" style="flex:1" />
              <button type="button" class="btn-ghost login-code-btn"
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

        <div v-if="mode === 'login'" class="login-demo">
          <button type="button" class="btn-ghost login-demo-btn" @click="fillDemo">填入演示账号</button>
          <span class="login-demo-hint">{{ demoAccount.phone }} / {{ demoAccount.password }}</span>
        </div>

        <button type="button" class="btn-primary login-submit" :disabled="loading" @click="submit">
          {{ loading ? '处理中…' : (mode === 'login' ? '登录' : '注册') }}
        </button>

        <div v-if="mode === 'login'" class="login-aux">
          <div class="login-aux-group">
            <!-- 商户端是独立登录态：入口直接给到商户工作台，未登录时显示商户登录 -->
            <router-link to="/merchant/verify" class="login-aux-link">商家登录</router-link>
            <router-link to="/admin/login" class="login-aux-link">管理员登录</router-link>
          </div>
          <router-link to="/reset-password" class="login-aux-link">忘记密码？</router-link>
        </div>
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
/* 右侧白底表单：方角黑描边卡片，与左侧黑块构成海报式对开 */
.login-card {
  width: 100%;
  max-width: 400px;
  padding: 36px 32px 32px;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.login-tabs { margin-bottom: 24px; }
.login-tab {
  padding: 0 0 7px;
  border: 0;
  border-bottom: 3px solid transparent;
  background: none;
  font-family: var(--font-sans);
  font-size: 16px;
}
.login-tab.on { border-bottom-color: var(--lime); }
/* 黑底上的强调：白色文字保持可读，荧光绿只做下划粗线 */
.login-quote .accent-text {
  padding-bottom: 2px;
  border-bottom: 10px solid var(--lime);
  background: none;
}
/* 黑区页脚：给版面下半部一个锚点 */
.login-foot {
  position: absolute;
  left: clamp(40px, 7vw, 110px);
  bottom: 40px;
  margin: 0;
  font-size: 12px;
  letter-spacing: .08em;
  color: rgba(255, 255, 255, .5);
}
.login-code-row { display: flex; gap: 8px; width: 100%; }
.login-code-btn { white-space: nowrap; }
.login-demo {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 12px;
  margin: 0 0 16px;
}
.login-demo-btn { padding: 8px 12px; font-size: 13px; }
.login-demo-hint {
  font-size: 14px;
  color: var(--ink-mute);
  font-variant-numeric: tabular-nums;
}
.login-submit {
  width: 100%;
  min-height: 48px;
  margin-top: 4px;
  font-size: 16px;
  letter-spacing: .18em;
}
.login-aux {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px 16px;
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px solid var(--line);
}
.login-aux-group { display: flex; gap: 16px; }
.login-aux-link {
  padding-bottom: 1px;
  border-bottom: 2px solid transparent;
  font-size: 14px;
  color: var(--ink-soft);
  text-decoration: none;
  transition: color .16s ease, border-color .16s ease;
}
.login-aux-link:hover { color: var(--ink); border-bottom-color: var(--lime); }

:deep(.el-form-item) { margin-bottom: 18px; }
:deep(.el-form-item__label) {
  padding-bottom: 6px;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.6;
  color: var(--ink-soft);
}
:deep(.el-input__wrapper) { min-height: 46px; padding: 0 12px; }

@media (max-width: 900px) {
  /* 单列：黑色刊头 + 表单区占满剩余视口，卡片垂直居中 */
  .login-screen { grid-template-columns: 1fr; grid-template-rows: auto 1fr; align-content: start; }
  /* 窄屏保留一张黑色刊头，别把海报语言整个丢掉 */
  .login-visual {
    display: flex;
    min-height: 0;
    padding: 32px 24px 28px;
    justify-content: flex-start;
  }
  .login-quote { margin-top: 16px; font-size: 40px; }
  .rule { width: 48px; height: 2px; margin: 20px 0 0; }
  .login-note, .login-points { display: none; }
  .login-foot { display: none; }
  .login-form { min-height: auto; padding: 32px 16px 48px; border-left: 0; }
  .login-card { max-width: 420px; padding: 28px 24px 24px; }
}
@media (max-width: 430px) {
  .login-visual { padding: 28px 20px 24px; }
  .login-quote { font-size: 34px; }
  .login-card { padding: 24px 18px 20px; }
}
</style>