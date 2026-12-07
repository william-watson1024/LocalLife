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
  <div class="admin-login">
    <section class="login-poster">
      <div class="poster-brand">
        <span class="poster-dot" aria-hidden="true"></span>
        <span class="poster-brand-name">本地生活</span>
        <span class="poster-brand-tag">管理端</span>
      </div>

      <div class="poster-main">
        <p class="poster-eyebrow">内部系统 · 仅限管理员</p>
        <h1 class="poster-title">
          平台运营<br />
          <span class="poster-accent">管理后台</span>
        </h1>
        <p class="poster-note">
          平台运营与财务的独立入口。登录态与用户端、商户端互不影响，
          此前在用户端登录的管理员也需要在这里重新登录。
        </p>
        <ul class="poster-points">
          <li>看板与全状态订单查询</li>
          <li>用户、商家与评价管理</li>
          <li>退款、对账与结算处理</li>
        </ul>
      </div>

      <p class="poster-foot">本地生活 · 平台管理团队</p>
    </section>

    <section class="login-side">
      <div class="login-card">
        <p class="eyebrow">内部入口</p>
        <h2 class="login-title">管理员登录</h2>
        <p class="login-sub">使用管理员账号进入后台。演示环境可先填入下方账号，再点击进入。</p>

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

        <p v-if="errorText" class="login-error" role="alert">{{ errorText }}</p>

        <div class="login-demo">
          <button type="button" class="btn-ghost btn-sm" @click="fillDemo">填入演示账号</button>
          <span class="login-demo-hint">账号 {{ demoAccount.username }} · 密码 {{ demoAccount.password }}</span>
        </div>

        <button type="button" class="btn-primary login-submit" :disabled="loading" @click="submit()">
          {{ loading ? '登录中…' : '进入管理端' }}
        </button>

        <router-link to="/merchants" class="login-back">← 返回用户端</router-link>
      </div>
    </section>

    <el-dialog v-model="captchaVisible" width="min(420px, calc(100vw - 32px))" align-center
               :show-close="false" class="admin-captcha-dialog" :close-on-click-modal="false">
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
/* 左黑板海报 + 右白表单；窄屏收成「顶部黑板 + 下面表单」 */
.admin-login {
  min-height: 100vh;
  display: grid;
  grid-template-columns: minmax(0, 1.05fr) minmax(400px, .95fr);
  background: #fff;
}

.login-poster {
  position: relative;
  display: flex;
  flex-direction: column;
  padding: 48px clamp(32px, 5vw, 80px);
  background: var(--ink);
  color: #fff;
  overflow: hidden;
}
.login-poster::after {
  content: "";
  position: absolute;
  right: -100px;
  bottom: -120px;
  width: 420px;
  height: 420px;
  border: 2px solid rgba(255, 255, 255, .12);
  transform: rotate(18deg);
  pointer-events: none;
}

.poster-brand {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 12px;
}
.poster-dot { width: 13px; height: 13px; border-radius: 50%; background: var(--lime); }
.poster-brand-name { font-size: 21px; font-weight: 800; letter-spacing: -.02em; }
.poster-brand-tag {
  padding: 4px 8px;
  border: 1px solid rgba(255, 255, 255, .38);
  border-radius: 0;
  font-size: 11px;
  font-weight: 600;
  letter-spacing: .08em;
  color: rgba(255, 255, 255, .72);
}

.poster-main {
  position: relative;
  z-index: 1;
  margin: auto 0;
  padding: 56px 0;
  max-width: 560px;
}
.poster-eyebrow {
  display: inline-block;
  margin: 0;
  padding: 4px 8px;
  background: var(--lime);
  font-family: var(--font-sans);
  font-size: 12px;
  font-weight: 700;
  line-height: 1.6;
  letter-spacing: .08em;
  color: var(--ink);
}
.poster-title {
  margin: 24px 0 0;
  font-family: var(--font-display);
  font-size: clamp(44px, 5.4vw, 84px);
  font-weight: 700;
  line-height: 1.05;
  letter-spacing: -.01em;
  color: #fff;
}
.poster-accent {
  display: inline-block;
  margin-top: 8px;
  padding: 0 12px 4px;
  color: var(--ink);
  background: var(--lime);
}
.poster-note {
  margin: 24px 0 0;
  max-width: 440px;
  font-size: 15px;
  line-height: 1.9;
  color: rgba(255, 255, 255, .7);
}
.poster-points {
  list-style: none;
  margin: 32px 0 0;
  padding: 0;
  display: grid;
  gap: 12px;
}
.poster-points li {
  display: flex;
  align-items: baseline;
  gap: 12px;
  font-size: 14px;
  line-height: 1.6;
  color: rgba(255, 255, 255, .78);
}
.poster-points li::before {
  content: "";
  flex: 0 0 8px;
  width: 8px;
  height: 8px;
  background: var(--lime);
  transform: translateY(-2px);
}
.poster-foot {
  position: relative;
  z-index: 1;
  margin: 0;
  font-size: 12px;
  letter-spacing: .08em;
  color: rgba(255, 255, 255, .55);
}

.login-side {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 48px 32px;
  background: #fff;
}
.login-card { width: 100%; max-width: 380px; }
.login-title {
  margin: 16px 0 0;
  font-size: clamp(28px, 3vw, 36px);
  line-height: 1.15;
  letter-spacing: -.01em;
}
.login-sub {
  margin: 12px 0 28px;
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
}
.login-card :deep(.el-form-item__label) {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-soft);
}
.login-card :deep(.el-form-item) { margin-bottom: 20px; }
.login-error {
  margin: 0 0 16px;
  padding: 12px 16px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 13px;
  line-height: 1.6;
  color: var(--danger);
}
.login-demo {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin: 0 0 20px;
}
.login-demo-hint { font-size: 13px; color: var(--ink-mute); }
.login-submit { width: 100%; padding: 16px 24px; margin-top: 4px; }
.login-back {
  display: inline-block;
  margin-top: 20px;
  padding-bottom: 4px;
  border-bottom: 2px solid transparent;
  font-size: 13px;
  color: var(--ink-soft);
  text-decoration: none;
  transition: color .16s ease, border-color .16s ease;
}
.login-back:hover { color: var(--ink); border-bottom-color: var(--lime); }
.admin-login :focus-visible { outline-color: var(--ink); }
.login-poster :focus-visible { outline-color: var(--lime); }

@media (max-width: 900px) {
  .admin-login { grid-template-columns: 1fr; }
  .login-poster { padding: 24px 20px 32px; }
  .login-poster::after {
    right: -80px;
    top: -60px;
    bottom: auto;
    width: 240px;
    height: 240px;
  }
  .poster-main { margin: 0; padding: 28px 0 0; max-width: none; }
  .poster-title { margin-top: 16px; font-size: clamp(34px, 9vw, 48px); }
  .poster-note { margin-top: 16px; max-width: none; font-size: 13px; line-height: 1.8; }
  .poster-points, .poster-foot { display: none; }
  .login-side { align-items: flex-start; padding: 32px 20px 48px; }
  .login-title { font-size: 26px; }
  .login-sub { margin-bottom: 24px; }
}
</style>

<!-- 弹窗被 teleport 到 body，根节点样式不能走 scoped -->
<style>
.admin-captcha-dialog {
  background: #fff;
  border: 2px solid var(--ink);
  border-radius: 0;
  box-shadow: none;
}
.admin-captcha-dialog .el-dialog__header { display: none; }
.admin-captcha-dialog .el-dialog__body { padding: 28px 24px 20px; }
.admin-captcha-dialog .cap-head { text-align: center; margin-bottom: 20px; }
.admin-captcha-dialog .cap-title {
  font-family: var(--font-display);
  font-size: 22px;
  font-weight: 700;
  letter-spacing: .02em;
  color: var(--ink);
}
.admin-captcha-dialog .cap-sub { margin-top: 8px; font-size: 13px; color: var(--ink-mute); }
.admin-captcha-dialog .cap-foot {
  margin-top: 16px;
  text-align: center;
  font-size: 13px;
  color: var(--ink-soft);
  cursor: pointer;
}
.admin-captcha-dialog .cap-foot:hover {
  color: var(--ink);
  text-decoration: underline;
  text-decoration-color: var(--lime);
  text-underline-offset: 4px;
}
</style>
