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
      <div class="ornament"></div>
      <div class="ornament ornament-sm"></div>

      <div class="login-copy">
        <p class="eyebrow">Account Recovery</p>
        <h1 class="login-quote">
          找回<br />
          <span class="gold-text">登录密码</span>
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
            <div style="display:flex;gap:10px;width:100%">
              <el-input v-model="form.code" placeholder="6 位数字" maxlength="6" size="large" style="flex:1" />
              <button type="button" class="btn-ghost" style="white-space:nowrap"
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

        <button class="btn-gold" style="width:100%;margin-top:10px;padding:13px 22px"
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
        <div class="cap-title">安全验证</div>
        <div class="cap-sub">完成拼图以发送短信</div>
      </div>
      <!-- v-if：每次打开都重新挂载，避免上次「已验证」的状态和旧 captchaId 残留 -->
      <SliderCaptcha v-if="captchaVisible" @success="onSliderPass" />
      <div class="cap-foot" @click="captchaVisible = false">取消</div>
    </el-dialog>
  </div>
</template>

<style>
/* 和 Login.vue 的滑块弹窗保持同一套外观：本页可能先于登录页被直接打开 */
.captcha-dialog {
  background: linear-gradient(180deg, #16161a, #0c0c0f) !important;
  border: 1px solid rgba(196, 158, 58, .25);
  border-radius: 18px;
  box-shadow: 0 40px 100px rgba(0, 0, 0, .8);
}
.captcha-dialog .el-dialog__header { display: none; }
.captcha-dialog .el-dialog__body { padding: 26px 26px 18px; }
.cap-head { text-align: center; margin-bottom: 18px; }
.cap-title { font-family: var(--font-serif); font-size: 20px; letter-spacing: .08em; }
.cap-sub { margin-top: 6px; font-size: 12px; color: var(--text-3); letter-spacing: .12em; }
.cap-foot {
  text-align: center; margin-top: 14px; font-size: 12px;
  color: var(--text-3); letter-spacing: .12em; cursor: pointer;
}
.cap-foot:hover { color: var(--gold-3); }
</style>

<style scoped>
.rp-sub {
  margin: -14px 0 24px;
  font-size: 12.5px;
  line-height: 1.8;
  color: var(--text-3);
  letter-spacing: .04em;
}
.rp-links { display: flex; justify-content: center; margin-top: 16px; }
.rp-link {
  font-size: 12px;
  letter-spacing: .08em;
  color: var(--text-3);
  text-decoration: none;
  transition: color .2s ease;
}
.rp-link:hover { color: var(--gold-4); }
</style>
