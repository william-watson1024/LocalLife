<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElNotification } from 'element-plus'
import { api, merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import MerchantShell from '../components/MerchantShell.vue'
import SliderCaptcha from '../components/SliderCaptcha.vue'

const router = useRouter()

const form = ref({
  phone: '',
  password: '',
  confirmPassword: '',
  storeName: '',
  category: '',
  address: ''
})

const categories = ref([])
const smsCode = ref('')
const countdown = ref(0)
const sending = ref(false)
const submitting = ref(false)

const captchaVisible = ref(false)
const passToken = ref('')
let timer = null

/* ---------------- 品类 ---------------- */

async function loadCategories() {
  try {
    categories.value = (await merchantApi.registerCategories()) || []
  } catch {
    // 接口失败不挡注册：下拉为空时仍可手动输入品类
    categories.value = []
  }
}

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
  const storeName = f.storeName.trim()
  if (storeName.length < 2 || storeName.length > 32) return '店铺名称为 2-32 个字符'
  const category = f.category.trim()
  if (!category) return '请选择品类'
  if (category.length > 32) return '品类最多 32 个字符'
  if (!f.address.trim()) return '请输入店铺地址'
  if (f.address.trim().length > 255) return '地址最多 255 个字符'
  return ''
}

async function submit() {
  if (submitting.value) return
  const error = validate()
  if (error) return ElMessage.warning(error)

  submitting.value = true
  try {
    const data = await merchantApi.register({
      phone: form.value.phone,
      code: smsCode.value,
      password: form.value.password,
      storeName: form.value.storeName.trim(),
      category: form.value.category.trim(),
      address: form.value.address.trim()
    })
    // 后端注册即签发 token：直接落本地登录态，不用再让用户登一次
    merchantAuth.login(data)
    ElMessage.success('入驻成功，已自动登录；请完善资料并点击开业')
    // 新店默认待开业，先落到门店资料页：完善资料 → 点击开业，C 端才会展示
    router.replace('/merchant/profile')
  } catch {
    // 注册失败时旧通行证已经没用了（验证码一次性或请求未发出去），清掉重拖
    passToken.value = ''
  } finally {
    submitting.value = false
  }
}

onMounted(() => {
  loadCategories()
})
</script>

<template>
  <MerchantShell>
    <section class="mr-panel panel">
      <p class="eyebrow">本地生活商户</p>
      <h1 class="mr-title">商家入驻</h1>
      <p class="mr-sub">无需 C 端账号，填完店铺信息即可登录商户工作台；完善资料并点击开业后，C 端才会展示。</p>

      <el-form class="mr-form" label-position="top" @submit.prevent="submit">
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

        <div class="mr-grid">
          <el-form-item label="密码">
            <el-input v-model="form.password" type="password" show-password maxlength="32"
                      size="large" placeholder="6-32 位" />
          </el-form-item>
          <el-form-item label="确认密码">
            <el-input v-model="form.confirmPassword" type="password" show-password maxlength="32"
                      size="large" placeholder="再输一次密码" @keyup.enter="submit" />
          </el-form-item>

          <el-form-item label="店铺名称">
            <el-input v-model="form.storeName" maxlength="32" size="large" placeholder="2-32 个字符" />
          </el-form-item>
          <el-form-item label="品类">
            <el-select v-model="form.category" filterable allow-create default-first-option
                       size="large" placeholder="选择或输入品类" style="width:100%">
              <el-option v-for="c in categories" :key="c" :label="c" :value="c" />
            </el-select>
          </el-form-item>
        </div>

        <el-form-item label="店铺地址">
          <el-input v-model="form.address" maxlength="255" size="large"
                    placeholder="详细到门牌号，例如：朝阳区建国路 88 号 1 层" />
        </el-form-item>
      </el-form>

      <button type="button" class="btn-primary mr-submit" :disabled="submitting" @click="submit">
        {{ submitting ? '开店中…' : '立即开店' }}
      </button>

      <p class="mr-switch">
        已有商家账号？<router-link to="/merchant/verify">去登录</router-link>
      </p>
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
  </MerchantShell>
</template>

<style scoped>
.mr-panel { margin-top: 4vh; padding: 32px clamp(20px, 5vw, 36px) 28px; }
.mr-title {
  margin: 16px 0 0;
  font-size: clamp(30px, 5vw, 40px);
  line-height: 1.12;
  letter-spacing: 0;
}
.mr-sub { margin: 12px 0 28px; font-size: 14px; line-height: 1.8; color: var(--text-2); }
.mr-form { margin-top: 4px; }
.mr-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 0 16px; }
.mr-code { display: flex; gap: 10px; width: 100%; align-items: center; }
.mr-code .el-input { flex: 1; min-width: 0; }
.mr-code .btn-ghost { white-space: nowrap; }
.mr-submit { width: 100%; margin-top: 8px; padding: 13px 22px; font-size: 16px; }
.mr-switch {
  margin: 20px 0 0;
  font-size: 13px;
  color: var(--text-3);
  text-align: center;
}
.mr-switch a {
  color: var(--ink);
  font-weight: 600;
  text-decoration: none;
  border-bottom: 2px solid var(--lime);
  padding-bottom: 1px;
}
.mr-switch a:hover { color: var(--text-2); border-bottom-color: var(--ink); }

@media (max-width: 560px) {
  .mr-grid { grid-template-columns: 1fr; }
  .mr-panel { margin-top: 2vh; padding: 24px 18px 24px; }
}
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
