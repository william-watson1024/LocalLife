<script setup>
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { adminApi } from '../api'
import { adminAuth, isAdminRole } from '../store/adminAuth'
import SliderCaptcha from '../components/SliderCaptcha.vue'

const router = useRouter()

const form = ref({ username: '', password: '' })
const loading = ref(false)
const errorText = ref('')

// 演示账号：seed/028 建的超管，账号和密码都是 admin。只做一键填入，不自动提交。
const demoAccount = { username: 'admin', password: 'admin' }

function fillDemo() {
  form.value.username = demoAccount.username
  form.value.password = demoAccount.password
}

// 和 C 端登录一致：账号失败次数达到阈值后，后端返回 428，先过滑块再提交。
const captchaVisible = ref(false)

function openCaptcha() {
  captchaVisible.value = true
}

function onSliderPass(token) {
  captchaVisible.value = false
  submit(token)
}

async function submit(loginPassToken) {
  errorText.value = ''
  if (!form.value.username.trim()) return ElMessage.warning('请输入管理员账号')
  if (!form.value.password) return ElMessage.warning('请输入密码')

  loading.value = true
  try {
    const payload = {
      username: form.value.username.trim(),
      password: form.value.password
    }
    if (loginPassToken) payload.passToken = loginPassToken
    const data = await adminApi.login(payload)
    // 后端只给管理员签发 token；这里再兜底校验一次，避免异常数据进入管理端。
    if (!data?.token || !isAdminRole(data.role)) {
      errorText.value = '管理员身份校验失败，请使用管理员账号登录'
      return
    }
    adminAuth.login(data)
    ElMessage.success('欢迎回来')
    router.replace('/admin/dashboard')
  } catch (e) {
    // 428：账号异常，要求先过滑块
    if (e.code === 428) {
      openCaptcha()
      return
    }
    if (e.kind === 'network') {
      errorText.value = '网络异常，请稍后重试'
    } else {
      errorText.value = e.message || '登录失败，请稍后重试'
    }
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="admin-login-screen">
    <div class="admin-login-glow"></div>

    <section class="admin-login-card panel">
      <div class="admin-login-brand">
        <span class="brand-mark"></span>
        <div>
          <p class="eyebrow">Local Life · Admin Console</p>
          <h1 class="admin-login-title">管理端</h1>
        </div>
      </div>

      <p class="admin-login-sub">
        平台运营与财务的独立入口，仅管理员账号可进入。<br />
        管理端登录态已独立，此前在用户端登录的管理员也需要在这里重新登录。
      </p>

      <el-form label-position="top" @submit.prevent="submit()">
        <el-form-item label="管理员账号">
          <el-input v-model="form.username" placeholder="管理员账号"
                    maxlength="32" size="large" autocomplete="username" />
        </el-form-item>

        <el-form-item label="密码">
          <el-input v-model="form.password" type="password" show-password
                    placeholder="登录密码" maxlength="32" size="large"
                    autocomplete="current-password" @keyup.enter="submit()" />
        </el-form-item>
      </el-form>

      <p v-if="errorText" class="admin-login-error">{{ errorText }}</p>

      <div class="admin-login-demo">
        <button type="button" class="btn-ghost btn-sm" @click="fillDemo">填入演示账号</button>
        <span class="admin-login-demo-hint">{{ demoAccount.username }} / {{ demoAccount.password }}</span>
      </div>

      <button class="btn-gold admin-login-submit" :disabled="loading" @click="submit()">
        {{ loading ? '登录中…' : '进入管理端' }}
      </button>

      <router-link to="/merchants" class="admin-login-back">返回用户端</router-link>
    </section>

    <el-dialog v-model="captchaVisible" width="min(420px, 92vw)" align-center :show-close="false"
               class="admin-captcha-dialog" :close-on-click-modal="false">
      <div class="cap-head">
        <div class="cap-title">安全验证</div>
        <div class="cap-sub">该账号尝试次数过多，请先验证</div>
      </div>
      <!-- v-if：每次打开都重新挂载，避免上次「已验证」的状态和旧 captchaId 残留 -->
      <SliderCaptcha v-if="captchaVisible" @success="onSliderPass" />
      <div class="cap-foot" @click="captchaVisible = false">取消</div>
    </el-dialog>
  </div>
</template>

<style scoped>
.admin-login-screen {
  position: relative;
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 56px 24px;
  overflow: hidden;
}

.admin-login-glow {
  position: absolute;
  inset: -20% -10% auto;
  height: 70vh;
  background: radial-gradient(760px 420px at 50% 0%, rgba(201, 162, 39, .18), transparent 65%);
  pointer-events: none;
}

.admin-login-card {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 440px;
  padding: 38px 36px 30px;
  border-radius: 20px;
}

.admin-login-brand {
  display: flex;
  align-items: center;
  gap: 14px;
}

.admin-login-title {
  margin: 6px 0 0;
  font-size: 34px;
  letter-spacing: .26em;
  line-height: 1.1;
}

.admin-login-sub {
  margin: 20px 0 26px;
  font-size: 12px;
  line-height: 1.9;
  letter-spacing: .06em;
  color: var(--text-3);
}

.admin-login-error {
  margin: 0 0 14px;
  padding: 9px 12px;
  border: 1px solid rgba(217, 83, 79, .38);
  border-radius: var(--r-sm);
  background: rgba(217, 83, 79, .09);
  color: #e6a5a3;
  font-size: 12px;
  line-height: 1.6;
}

.admin-login-demo {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 2px 0 18px;
}
.admin-login-demo-hint {
  font-size: 11.5px;
  letter-spacing: .04em;
  color: var(--text-3);
}

.admin-login-submit {
  width: 100%;
  padding: 13px 22px;
}

.admin-login-back {
  display: block;
  margin-top: 18px;
  text-align: center;
  font-size: 12px;
  letter-spacing: .1em;
  color: var(--text-3);
  text-decoration: none;
  transition: color .2s ease;
}
.admin-login-back:hover { color: var(--gold-4); }

/* 390 宽下 .eyebrow 的 .32em 字距会把“LOCAL LIFE · ADMIN CONSOLE”挤成两行 */
@media (max-width: 480px) {
  .admin-login-card { padding: 30px 22px 26px; }
  .eyebrow { font-size: 10px; letter-spacing: .18em; }
}

</style>

<!-- 弹窗被 teleport 到 body，不能用 scoped 样式命中 -->
<style>
.admin-captcha-dialog {
  background: linear-gradient(180deg, #16161a, #0c0c0f) !important;
  border: 1px solid rgba(196, 158, 58, .25);
  border-radius: 18px;
  box-shadow: 0 40px 100px rgba(0, 0, 0, .8);
}
.admin-captcha-dialog .el-dialog__header { display: none; }
.admin-captcha-dialog .el-dialog__body { padding: 26px 26px 18px; }
.admin-captcha-dialog .cap-head { text-align: center; margin-bottom: 18px; }
.admin-captcha-dialog .cap-title { font-family: var(--font-serif); font-size: 20px; letter-spacing: .08em; }
.admin-captcha-dialog .cap-sub { margin-top: 6px; font-size: 12px; color: var(--text-3); letter-spacing: .12em; }
.admin-captcha-dialog .cap-foot {
  text-align: center; margin-top: 14px; font-size: 12px;
  color: var(--text-3); letter-spacing: .12em; cursor: pointer;
}
.admin-captcha-dialog .cap-foot:hover { color: var(--gold-3); }
</style>
