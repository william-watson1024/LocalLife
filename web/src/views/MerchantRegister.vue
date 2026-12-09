<script setup>
import { ref } from 'vue'
import { ElMessage, ElNotification } from 'element-plus'
import { api, merchantApi } from '../api'
import SliderCaptcha from '../components/SliderCaptcha.vue'

// 入驻只收登录必要信息；店名/品类/地址登录后在「门店资料」里填，
// 这里先落占位值，新店默认待开业，C 端不会展示。
const form = ref({
  phone: '',
  password: '',
  confirmPassword: ''
})

const smsCode = ref('')
const countdown = ref(0)
const sending = ref(false)
const submitting = ref(false)

const captchaVisible = ref(false)
const passToken = ref('')
// 注册成功后后端只回待审核状态、不签发 token，所以这里切到「已提交」面板，不再自动登录
const submitted = ref(null)
let timer = null

/* ---------------- 短信验证码 ---------------- */

function openCaptcha() {
  passToken.value = ''
  captchaVisible.value = true
}

function onSliderPass(token) {
  passToken.value = token
  captchaVisible.value = false
  doSend()
}

async function requestCode() {
  if (!/^1[3-9]\d{9}$/.test(form.value.phone)) return ElMessage.warning('请输入正确的手机号')
  if (!passToken.value) return openCaptcha()
  await doSend()
}

async function doSend() {
  sending.value = true
  try {
    // 短信通道是 C 端 /api/auth/sms/send 的公开接口，验证码按手机号存 Redis，商户注册共用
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
    // 429 是冷却：服务端没消费通行证，留着等冷却过去还能继续用；
    // 其它错误说明凭证本身已失效（过期 / IP 不匹配 / 已被用过），清掉重拖才是对的。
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

/* ---------------- 注册 ---------------- */

function validate() {
  const f = form.value
  if (!/^1[3-9]\d{9}$/.test(f.phone)) return '请输入正确的手机号'
  if (!/^\d{6}$/.test(smsCode.value)) return '请输入 6 位短信验证码'
  if (f.password.length < 6 || f.password.length > 32) return '密码长度为 6-32 位'
  if (f.password !== f.confirmPassword) return '两次输入的密码不一致'
  return ''
}

async function submit() {
  if (submitting.value) return
  const error = validate()
  if (error) return ElMessage.warning(error)

  submitting.value = true
  try {
    const phone = form.value.phone
    // 入驻需要平台审核：后端不再签发 token，只回 merchantId + auditStatus
    submitted.value = await merchantApi.register({
      phone,
      code: smsCode.value,
      password: form.value.password,
      // 先占位：店名用手机尾号，品类/地址标记待完善
      storeName: `小店${phone.slice(-4)}`,
      category: '未分类',
      address: '待完善'
    })
    ElMessage.success('入驻申请已提交，等待平台审核')
  } catch {
    // 注册失败时旧通行证已经没用了（验证码一次性或请求未发出去），清掉重拖
    passToken.value = ''
  } finally {
    submitting.value = false
  }
}

</script>

<template>
  <!-- 和登录页同一套骨架：左黑板海报 + 右白表单 -->
  <section class="auth">
    <aside class="auth-poster">
      <div class="auth-brand"><i aria-hidden="true"></i>本地生活</div>
      <div class="auth-poster-main">
        <h1 class="auth-title">
          <span class="auth-title-lead">开一家店</span>
          <span class="auth-title-tail"><em>从入驻开始</em></span>
        </h1>
        <p class="auth-sub">好店开张，从这里开始</p>
      </div>
    </aside>

    <section class="auth-panel">
      <div class="auth-card">
        <template v-if="!submitted">
          <h2>商家入驻</h2>

          <el-form label-position="top" @submit.prevent="submit">
            <el-form-item label="手机号">
              <el-input v-model="form.phone" maxlength="11" size="large"
                        placeholder="11 位手机号，注册后作为登录账号" />
            </el-form-item>

            <el-form-item label="短信验证码">
              <div class="mr-code">
                <el-input v-model="smsCode" maxlength="6" size="large" placeholder="6 位数字" />
                <button type="button" class="btn-ghost" :disabled="countdown > 0 || sending" @click="requestCode">
                  {{ countdown > 0 ? countdown + 's' : sending ? '…' : '获取验证码' }}
                </button>
              </div>
            </el-form-item>

            <el-form-item label="密码">
              <el-input v-model="form.password" type="password" show-password maxlength="32"
                        size="large" placeholder="6-32 位" />
            </el-form-item>
            <el-form-item label="确认密码">
              <el-input v-model="form.confirmPassword" type="password" show-password maxlength="32"
                        size="large" placeholder="再输一次密码" @keyup.enter="submit" />
            </el-form-item>
          </el-form>

          <button type="button" class="btn-primary auth-submit" :disabled="submitting" @click="submit">
            {{ submitting ? '提交中…' : '提交入驻申请' }}
          </button>

          <div class="auth-aux">
            <router-link to="/merchant/verify">已有账号，去登录</router-link>
          </div>
        </template>

        <template v-else>
          <h2>入驻申请已提交</h2>
          <div class="mr-done">
            <p class="mr-done-text">
              商家编号 <strong>#{{ submitted.merchantId }}</strong>，当前状态
              <span class="mr-done-tag">待审核</span>
            </p>
            <p class="mr-done-text">
              平台审核通过后，用刚才的手机号和密码登录即可进入商家后台。
              若审核被驳回，登录时会显示驳回原因。
            </p>
          </div>
          <router-link class="btn-primary auth-submit mr-done-link" to="/merchant/verify">
            去登录
          </router-link>
        </template>
      </div>
    </section>

    <el-dialog v-model="captchaVisible" width="min(420px, 92vw)" align-center :show-close="false"
               class="captcha-dialog mr-captcha" :close-on-click-modal="false">
      <div class="cap-head">
        <div class="cap-title">安全验证</div>
        <div class="cap-sub">完成拼图后发送验证码</div>
      </div>
      <!-- v-if：每次打开都重新挂载，避免上次「已验证」的状态和旧 captchaId 残留 -->
      <SliderCaptcha v-if="captchaVisible" @success="onSliderPass" />
      <div class="cap-foot" @click="captchaVisible = false">取消</div>
    </el-dialog>
  </section>
</template>

<style scoped>
.auth-submit {
  width: 100%;
  margin-top: 4px;
  padding: 14px 22px;
  font-size: 16px;
  letter-spacing: .12em;
}
.auth-card :deep(.el-form-item) { margin-bottom: 16px; }
.auth-card :deep(.el-form-item__label) {
  padding-bottom: 6px;
  font-size: 14px;
  font-weight: 700;
  line-height: 1.5;
  color: var(--ink);
}
.mr-code { display: flex; gap: 8px; width: 100%; align-items: center; }
.mr-code .el-input { flex: 1; min-width: 0; }
.mr-code .btn-ghost { padding: 11px 12px; white-space: nowrap; }

/* 提交成功后的「待审核」面板：不跳转、不自动登录，就地告诉商家下一步 */
.mr-done { display: grid; gap: 12px; margin: 6px 0 20px; }
.mr-done-text { margin: 0; font-size: 14px; line-height: 1.75; color: var(--text-3); }
.mr-done-text strong { color: var(--ink); }
.mr-done-tag {
  display: inline-block;
  padding: 1px 8px;
  font-size: 12px;
  font-weight: 700;
  color: var(--ink);
  border: 2px solid var(--ink);
  background: var(--lime);
}
.mr-done-link { display: block; text-align: center; text-decoration: none; }
</style>

<style>
/* el-dialog 被 teleport 到 body，scoped 样式进不去，只能写全局。
   用 .mr-captcha 额外限定，避免和 Login.vue 里同名的滑块弹窗互相覆盖。 */
.captcha-dialog.mr-captcha {
  background: #fff !important;
  border: 2px solid var(--ink) !important;
  border-radius: 0 !important;
  box-shadow: none !important;
}
.captcha-dialog.mr-captcha .el-dialog__header { display: none; }
.captcha-dialog.mr-captcha .el-dialog__body { padding: 26px 26px 18px; }
.mr-captcha .cap-head { text-align: center; margin-bottom: 16px; }
.mr-captcha .cap-title {
  font-family: var(--font-display);
  font-size: 22px;
  font-weight: 700;
  letter-spacing: .04em;
}
.mr-captcha .cap-sub { margin-top: 8px; font-size: 13px; color: var(--text-3); }
.mr-captcha .cap-foot {
  text-align: center;
  margin-top: 16px;
  font-size: 13px;
  color: var(--text-3);
  cursor: pointer;
}
.mr-captcha .cap-foot:hover { color: var(--ink); text-decoration: underline 2px var(--lime); }
</style>
