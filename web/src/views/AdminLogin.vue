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

// 演示账号：seed/028 建的超管，账号和密码都是 admin。只做一键填入，不自动提交，界面不显示明文。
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
  <!-- 三端统一登录骨架（styles/components.css 的 .auth / .auth-poster / .auth-brand /
       .auth-title / .auth-panel / .auth-card / .auth-aux / .auth-demo）。
       只放品牌 + 大标题 + 标题 + 表单：端身份由 h1 与右卡标题表达，不再加小标签、说明段与落款。 -->
  <section class="auth">
    <aside class="auth-poster">
      <div class="auth-brand"><i aria-hidden="true"></i>本地生活</div>
      <div class="auth-poster-main">
        <h1 class="auth-title">
          <span class="auth-title-lead">平台运营</span>
          <span class="auth-title-tail"><em>管理后台</em></span>
        </h1>
        <p class="auth-sub">每一笔，都算数</p>
      </div>
    </aside>

    <section class="auth-panel">
      <div class="auth-card">
        <h2>管理员登录</h2>

        <el-form label-position="top" @submit.prevent="submit()">
          <el-form-item label="账号">
            <el-input v-model="form.username"
                      maxlength="32" size="large" autocomplete="username" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input v-model="form.password" type="password" show-password maxlength="32"
                      size="large" autocomplete="current-password" @keyup.enter="submit()" />
          </el-form-item>
        </el-form>

        <p v-if="errorText" class="login-error" role="alert">{{ errorText }}</p>

        <button type="button" class="btn-primary auth-submit" :disabled="loading"
                data-testid="admin-login-submit" @click="submit()">
          {{ loading ? '登录中…' : '进入管理端' }}
        </button>

        <div class="auth-aux">
          <router-link to="/merchants">返回用户端</router-link>
        </div>

        <div class="auth-demo">
          <button type="button" class="btn-ghost btn-sm" @click="fillDemo">填入演示账号</button>
        </div>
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
  </section>
</template>

<style scoped>
/* 骨架尺寸全部由 .auth-* 给，这里只补本页特有：错误条、提交按钮、表单标签密度 */
.auth-card :deep(.el-form-item) { margin-bottom: 18px; }
.auth-card :deep(.el-form-item__label) {
  padding-bottom: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-soft);
}

.login-error {
  margin: 0 0 16px;
  padding: 12px 16px;
  border: 2px solid var(--danger);
  background: #fff;
  font-size: 13px;
  line-height: 1.6;
  color: var(--danger);
}

.auth-submit {
  width: 100%;
  margin-top: 4px;
  padding: 15px 24px;
  font-size: 16px;
  font-weight: 700;
  letter-spacing: .12em;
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
