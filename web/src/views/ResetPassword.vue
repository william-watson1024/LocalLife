<script setup>
import { onBeforeUnmount, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import { api, userApi } from '../api'
import SliderCaptcha from '../components/SliderCaptcha.vue'

const router = useRouter()

const form = ref({ phone: '', code: '', newPassword: '', confirmPassword: '' })
const submitting = ref(false)

const captchaVisible = ref(false)
const passToken = ref('')
const sending = ref(false)
const countdown = ref(0)
let timer = null

function openCaptcha() {
  passToken.value = ''
  captchaVisible.value = true
}

function onSliderPass(token) {
  passToken.value = token
  captchaVisible.value = false
  doSend()
}

/* ---------------- 短信：和登录/注册完全同一条链路 ---------------- */

async function requestCode() {
  if (!/^1[3-9]\d{9}$/.test(form.value.phone)) return ElMessage.warning('请输入正确的手机号')
  if (!passToken.value) return openCaptcha()
  await doSend()
}

async function doSend() {
  sending.value = true
  try {
    const res = await api.sendSms({ phone: form.value.phone, passToken: passToken.value })
    if (res && res.mockCode) {
      form.value.code = res.mockCode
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

onBeforeUnmount(() => clearInterval(timer))

/* ---------------- 重置 ---------------- */

function validate() {
  const f = form.value
  if (!/^1[3-9]\d{9}$/.test(f.phone)) return '请输入正确的手机号'
  if (!/^\d{6}$/.test(f.code)) return '请输入 6 位短信验证码'
  if (f.newPassword.length < 6 || f.newPassword.length > 32) return '新密码长度为 6-32 位'
  if (f.newPassword !== f.confirmPassword) return '两次输入的新密码不一致'
  return ''
}

async function submit() {
  if (submitting.value) return
  const error = validate()
  if (error) return ElMessage.warning(error)

  submitting.value = true
  try {
    await userApi.resetPassword({
      phone: form.value.phone,
      code: form.value.code,
      newPassword: form.value.newPassword
    })
    ElMessage.success('密码已重置，请使用新密码登录')
    router.replace('/login')
  } catch {
    // 验证码错误/过期、手机号未注册等业务错误已由请求层提示；
    // 保留手机号和验证码让用户重试（验证码一次性，成功后即失效）
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="login-screen">
    <section class="login-visual">
      <div class="login-copy">
        <p class="eyebrow">账号找回 · 安全验证</p>
        <h1 class="login-quote">
          找回<br />
          <span class="accent-text">登录密码</span>
        </h1>
        <div class="rule"></div>
        <p class="login-note">
          通过注册手机号验证身份，设置新密码后即可重新登录。<br />
          验证码 5 分钟内有效，请勿转发给他人。
        </p>

        <ul class="login-points">
          <li><span class="dot"></span>滑块验证，防止恶意刷短信</li>
          <li><span class="dot"></span>短信验证码一次性使用</li>
          <li><span class="dot"></span>重置后旧密码立即失效</li>
        </ul>
      </div>
      <p class="login-foot">本地生活 · 城市食单　第 37 期</p>
    </section>

    <section class="login-form">
      <div class="login-card">
        <div class="login-tabs">
          <div class="login-tab on">找回密码</div>
        </div>

        <p class="rp-sub">验证注册手机号后，设置一个新密码。</p>

        <el-form label-position="top" @submit.prevent="submit">
          <el-form-item label="手机号">
            <el-input v-model="form.phone" placeholder="11 位手机号" maxlength="11" size="large" />
          </el-form-item>

          <el-form-item label="短信验证码">
            <div class="rp-code-row">
              <el-input v-model="form.code" placeholder="6 位数字" maxlength="6" size="large" style="flex:1" />
              <button type="button" class="btn-ghost rp-code-btn"
                      :disabled="countdown > 0 || sending" @click="requestCode">
                {{ countdown > 0 ? countdown + 's' : sending ? '…' : '获取验证码' }}
              </button>
            </div>
          </el-form-item>

          <el-form-item label="新密码">
            <el-input v-model="form.newPassword" type="password" show-password maxlength="32"
                      placeholder="6-32 位字符" size="large" autocomplete="new-password" />
          </el-form-item>

          <el-form-item label="确认新密码">
            <el-input v-model="form.confirmPassword" type="password" show-password maxlength="32"
                      placeholder="再次输入新密码" size="large" autocomplete="new-password"
                      @keyup.enter="submit" />
          </el-form-item>
        </el-form>

        <button type="button" class="btn-primary rp-submit"
                :disabled="submitting" @click="submit">
          {{ submitting ? '提交中…' : '重置密码' }}
        </button>

        <div class="rp-links">
          <router-link to="/login" class="rp-link">返回登录</router-link>
        </div>
      </div>
    </section>

    <el-dialog v-model="captchaVisible" width="min(420px, calc(100vw - 32px))" align-center :show-close="false"
               class="captcha-dialog" :close-on-click-modal="false">
      <div class="cap-head">
        <div>
          <div class="cap-title">安全验证</div>
          <div class="cap-sub">完成拼图以发送短信</div>
        </div>
        <span class="cap-badge">滑块</span>
      </div>
      <!-- v-if：每次打开都重新挂载，避免上次「已验证」的状态和旧 captchaId 残留 -->
      <SliderCaptcha v-if="captchaVisible" @success="onSliderPass" />
      <div class="cap-foot" @click="captchaVisible = false">取消</div>
    </el-dialog>
  </div>
</template>

<!-- 弹窗被 teleport 到 body，样式不能 scoped；与 Login.vue 保持同一套外观 -->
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
.rp-sub {
  margin: -8px 0 24px;
  font-size: 14px;
  line-height: 1.75;
  color: var(--ink-mute);
}
.rp-code-row { display: flex; gap: 8px; width: 100%; }
.rp-code-btn { white-space: nowrap; }
.rp-submit {
  width: 100%;
  min-height: 48px;
  margin-top: 4px;
  font-size: 16px;
  letter-spacing: .18em;
}
.rp-links { display: flex; justify-content: center; margin-top: 20px; }
.rp-link {
  padding-bottom: 1px;
  border-bottom: 2px solid transparent;
  font-size: 14px;
  color: var(--ink-soft);
  text-decoration: none;
  transition: color .16s ease, border-color .16s ease;
}
.rp-link:hover { color: var(--ink); border-bottom-color: var(--lime); }

:deep(.el-form-item) { margin-bottom: 18px; }
:deep(.el-form-item__label) {
  padding-bottom: 6px;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.6;
  color: var(--ink-soft);
}
:deep(.el-input__wrapper) { min-height: 46px; padding: 0 12px; }

/* 与 Login.vue 同一套卡片：方角、2px 黑描边 */
.login-card {
  width: 100%;
  max-width: 400px;
  padding: 36px 32px 32px;
  border: 2px solid var(--ink);
  background: var(--ink-1);
}
.login-tabs { margin-bottom: 24px; }
/* 本页只有一个静态页签，不暗示可点 */
.login-tab { cursor: default; }
/* 黑底上的强调：白色文字保持可读，荧光绿只做下划粗线 */
.login-quote .accent-text {
  padding-bottom: 2px;
  border-bottom: 10px solid var(--lime);
  background: none;
}
/* 与 Login.vue 同一行页脚，锚住黑区下半部 */
.login-foot {
  position: absolute;
  left: clamp(40px, 7vw, 110px);
  bottom: 40px;
  margin: 0;
  font-size: 12px;
  letter-spacing: .08em;
  color: rgba(255, 255, 255, .5);
}

@media (max-width: 900px) {
  .login-screen { grid-template-columns: 1fr; grid-template-rows: auto 1fr; align-content: start; }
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
