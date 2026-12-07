<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { userApi } from '../api'
import { auth } from '../store/auth'
import PageState from '../components/PageState.vue'

const router = useRouter()

const loading = ref(true)
const profile = ref(null)
const nickname = ref('')
const savingNickname = ref(false)
const password = ref({ oldPassword: '', newPassword: '', confirmPassword: '' })
const changingPassword = ref(false)

// 没有头像列，用昵称首字做装饰性字母，不涉及上传
const monogram = computed(() => (profile.value?.nickname || '我').slice(0, 1))

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')

async function load() {
  loading.value = true
  try {
    const p = await userApi.me()
    profile.value = p
    nickname.value = p.nickname || ''
  } catch {
    // 请求层已提示；保持空态，避免把旧资料当成本次结果
  } finally {
    loading.value = false
  }
}

async function saveNickname() {
  if (savingNickname.value) return
  const value = nickname.value.trim()
  if (!value) return ElMessage.warning('昵称不能为空')
  if (value.length > 8) return ElMessage.warning('昵称最多 8 个字符')

  savingNickname.value = true
  try {
    const p = await userApi.updateMe({ nickname: value })
    profile.value = p
    nickname.value = p.nickname || ''
    // 顶部导航显示的是登录时缓存的昵称，保存后同步一下
    auth.updateNickname(p.nickname)
    ElMessage.success('昵称已更新')
  } catch {
    // 业务错误（空/超长）已由请求层提示
  } finally {
    savingNickname.value = false
  }
}

// 和后端 @Size(6, 32) + 新旧不能相同保持一致；前端先挡一轮，避免白跑接口
function validatePassword() {
  const f = password.value
  if (!f.oldPassword) return '请输入原密码'
  if (f.oldPassword.length < 6 || f.oldPassword.length > 32) return '原密码长度为 6-32 位'
  if (!f.newPassword) return '请输入新密码'
  if (f.newPassword.length < 6 || f.newPassword.length > 32) return '新密码长度为 6-32 位'
  if (f.newPassword === f.oldPassword) return '新密码不能与原密码相同'
  if (!f.confirmPassword) return '请再次输入新密码'
  if (f.newPassword !== f.confirmPassword) return '两次输入的新密码不一致'
  return ''
}

async function changePassword() {
  if (changingPassword.value) return
  const error = validatePassword()
  if (error) return ElMessage.warning(error)

  changingPassword.value = true
  try {
    await userApi.changePassword({
      oldPassword: password.value.oldPassword,
      newPassword: password.value.newPassword
    })
    password.value = { oldPassword: '', newPassword: '', confirmPassword: '' }
    ElMessage.success('密码已修改，下次登录请使用新密码')
  } catch {
    // 「原密码不正确」等业务错误由请求层提示，保持表单内容让用户重试
  } finally {
    changingPassword.value = false
  }
}

function logout() {
  auth.logout()
  router.push('/login')
}

onMounted(load)
</script>

<template>
  <div class="page">
    <header class="pf-head">
      <p class="eyebrow">会员中心</p>
      <h1 class="pf-title">我的<span class="accent-text">账户</span></h1>
      <p class="pf-head-sub">资料、密码与登录状态，都在这里管理。</p>
    </header>

    <PageState :loading="loading" :empty="!profile" empty-text="资料加载失败，请刷新重试">
      <section class="panel pf-hero">
        <div class="pf-monogram" aria-hidden="true">{{ monogram }}</div>

        <div class="pf-identity">
          <div class="pf-name-line">
            <h2 class="pf-name">{{ profile.nickname || '未设置昵称' }}</h2>
            <span v-if="profile.isAdmin" class="chip">管理员</span>
          </div>
          <p class="pf-meta">手机号 <span class="pf-num">{{ profile.phone }}</span></p>
          <p class="pf-meta">注册于 <span class="pf-num">{{ fmt(profile.createdAt) }}</span></p>
        </div>

        <button class="btn-ghost pf-logout" @click="logout">退出登录</button>
      </section>

      <div class="pf-grid">
        <section class="panel pf-panel">
          <div class="pf-panel-head">
            <h3 class="pf-panel-title">昵称</h3>
            <p class="pf-panel-sub">1-8 个字符，会显示在顶部导航里。</p>
          </div>

          <el-form label-position="top" @submit.prevent="saveNickname">
            <el-form-item label="昵称">
              <el-input v-model="nickname" maxlength="8" show-word-limit size="large"
                        placeholder="请输入昵称" />
            </el-form-item>
            <div class="pf-actions">
              <button class="btn-primary pf-btn" type="submit" :disabled="savingNickname">
                {{ savingNickname ? '保存中…' : '保存昵称' }}
              </button>
            </div>
          </el-form>
        </section>

        <section class="panel pf-panel">
          <div class="pf-panel-head">
            <h3 class="pf-panel-title">修改密码</h3>
            <p class="pf-panel-sub">修改后其他设备上的登录不会立即失效，下次登录请使用新密码。</p>
          </div>

          <el-form label-position="top" @submit.prevent="changePassword">
            <el-form-item label="原密码">
              <el-input v-model="password.oldPassword" type="password" show-password maxlength="32"
                        size="large" autocomplete="current-password" placeholder="请输入当前密码" />
            </el-form-item>
            <el-form-item label="新密码">
              <el-input v-model="password.newPassword" type="password" show-password maxlength="32"
                        size="large" autocomplete="new-password" placeholder="6-32 位字符" />
            </el-form-item>
            <el-form-item label="确认新密码">
              <el-input v-model="password.confirmPassword" type="password" show-password maxlength="32"
                        size="large" autocomplete="new-password" placeholder="再次输入新密码"
                        @keyup.enter="changePassword" />
            </el-form-item>
            <div class="pf-actions">
              <button class="btn-primary pf-btn" type="submit" :disabled="changingPassword">
                {{ changingPassword ? '提交中…' : '修改密码' }}
              </button>
            </div>
          </el-form>
        </section>
      </div>
    </PageState>
  </div>
</template>

<style scoped>
.pf-head { padding: 8px 0 32px; }
.pf-title {
  margin: 16px 0 0;
  font-size: clamp(32px, 4vw, 44px);
  line-height: 1.15;
}
.pf-head-sub { margin: 12px 0 0; font-size: 15px; line-height: 1.8; color: var(--ink-mute); }

/* 资料卡：方角黑描边，左侧邮箱风的首字方块改成荧光绿贴纸 */
.pf-hero {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 24px;
  margin-bottom: 24px;
  flex-wrap: wrap;
}
.pf-monogram {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 64px;
  width: 64px;
  height: 64px;
  border: 2px solid var(--ink);
  background: var(--lime);
  font-family: var(--font-display);
  font-size: 28px;
  font-weight: 700;
  line-height: 1;
  color: var(--ink);
}
.pf-identity { flex: 1; min-width: 0; }
.pf-name-line { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.pf-name {
  margin: 0;
  font-size: 24px;
  letter-spacing: .02em;
  line-height: 1.4;
  overflow-wrap: anywhere;
}
.pf-meta { margin: 8px 0 0; font-size: 14px; letter-spacing: .02em; color: var(--ink-mute); }
.pf-num { color: var(--ink-soft); font-variant-numeric: tabular-nums; }
.pf-logout { flex: 0 0 auto; }

/* 两栏各自内容高度差很大：不要互相拉满，否则「昵称」卡底部会留一大片空白。
   grid 的 align-items + 子项 align-self 双保险，任何重排都不会把左卡拉高。 */
.pf-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 24px; align-items: start; }
.pf-panel { padding: 24px; align-self: start; height: auto; }
.pf-panel-head { margin-bottom: 20px; }
.pf-panel-title {
  margin: 0;
  font-size: 20px;
  line-height: 1.4;
}
.pf-panel-title::before {
  content: "";
  display: inline-block;
  width: 10px;
  height: 10px;
  margin-right: 10px;
  border: 2px solid var(--ink);
  background: var(--lime);
  vertical-align: 2px;
}
.pf-panel-sub { margin: 8px 0 0; font-size: 14px; line-height: 1.75; color: var(--ink-mute); }
.pf-actions { display: flex; justify-content: flex-end; margin-top: 8px; }
.pf-btn { min-width: 128px; }

:deep(.el-form-item) { margin-bottom: 18px; }
:deep(.el-form-item__label) {
  padding-bottom: 6px;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.6;
  color: var(--ink-soft);
}
:deep(.el-input__wrapper) { min-height: 46px; padding: 0 12px; }

@media (max-width: 860px) {
  .pf-grid { grid-template-columns: 1fr; }
  .pf-panel { padding: 20px 16px; }
  .pf-hero { padding: 20px 16px; }
  .pf-logout { width: 100%; justify-content: center; }
  .pf-btn { width: 100%; }
}
@media (max-width: 430px) {
  .pf-monogram { flex-basis: 56px; width: 56px; height: 56px; font-size: 24px; }
  .pf-name { font-size: 21px; }
}
</style>
