<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { merchantApi } from '../api'
import { merchantAuth } from '../store/merchantAuth'
import PageState from '../components/PageState.vue'

const loggedIn = computed(() => !!merchantAuth.token && !!merchantAuth.staff)

const loginForm = ref({ phone: '', password: '' })
const loggingIn = ref(false)

const codeInput = ref('')
const loadingPreview = ref(false)
const verifying = ref(false)
const current = ref(null)

const today = ref([])
const todayLoading = ref(false)

/* 每次预览一个序号：输入一变就 ++，在途响应回来时序号对不上就丢弃。
   只靠「输入是否等于请求码」不够——改了又改回来时，两次请求会互相覆盖。 */
let previewSeq = 0

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

function codeText(code) {
  const s = String(code || '')
  return /^\d{8}$/.test(s) ? s.slice(0, 4) + ' ' + s.slice(4) : s
}

// 只留数字并封顶 8 位：粘贴「1234 5678」也能直接用
function onCodeInput(v) {
  const next = String(v || '').replace(/\D/g, '').slice(0, 8)
  if (next === codeInput.value) return

  codeInput.value = next
  // 输入一变旧预览立刻作废：卡片清掉、在途响应作废、按钮恢复可查，
  // 免得用户看着 A 的预览去核销刚输入的 B。
  previewSeq++
  current.value = null
  loadingPreview.value = false
}

async function submitLogin() {
  if (loggingIn.value) return
  const phone = loginForm.value.phone.trim()
  if (!phone) return ElMessage.warning('请输入手机号')
  if (!loginForm.value.password) return ElMessage.warning('请输入密码')

  loggingIn.value = true
  try {
    const data = await merchantApi.login({ phone, password: loginForm.value.password })
    merchantAuth.login(data)
    loginForm.value.password = ''
    ElMessage.success('登录成功')
    await loadToday()
  } catch { /* 已提示 */ } finally {
    loggingIn.value = false
  }
}

function logout() {
  merchantAuth.logout()
  current.value = null
  today.value = []
  codeInput.value = ''
}

async function loadToday() {
  todayLoading.value = true
  try {
    today.value = (await merchantApi.today()) || []
  } catch {
    today.value = []
  } finally {
    todayLoading.value = false
  }
}

async function preview() {
  if (loadingPreview.value) return
  const code = codeInput.value
  if (!/^\d{8}$/.test(code)) return ElMessage.warning('请输入 8 位券码')

  const seq = ++previewSeq
  loadingPreview.value = true
  current.value = null
  try {
    const res = await merchantApi.preview(code)
    // 响应回来时输入可能已经改了：只接受仍然对应当前输入的这一次
    if (seq !== previewSeq || codeInput.value !== code) return
    current.value = res
  } catch {
    // 不存在 / 非本店 / 状态不可核销：后端已经给出可读提示，这里只清掉旧预览
    if (seq === previewSeq) current.value = null
  } finally {
    if (seq === previewSeq) loadingPreview.value = false
  }
}

async function verify() {
  if (!current.value || verifying.value || current.value.alreadyVerified) return

  const code = codeInput.value
  // 双保险：正常情况下卡片只会在输入与券码一致时出现，这里再挡一次
  if (current.value.voucherCode !== code) {
    current.value = null
    return ElMessage.warning('券码已修改，请重新查询')
  }

  verifying.value = true
  try {
    const res = await merchantApi.verify(code)
    if (codeInput.value === code) {
      // 接口的 alreadyVerified 说的是「这次调用之前是否已核销」，
      // 首次核销返回 false；卡片此刻已经是核销后的状态，要本地切成 true，收起确认按钮。
      current.value = { ...res, alreadyVerified: true }
    }
    if (res.alreadyVerified) ElMessage.info('该券已核销过')
    else ElMessage.success('核销成功')
    await loadToday()
  } catch { /* 已提示 */ } finally {
    verifying.value = false
  }
}

onMounted(() => {
  if (loggedIn.value) loadToday()
})
</script>

<template>
  <div class="mv-shell">
    <header class="mv-top">
      <div class="mv-brand">
        本地生活<span class="mv-brand-sub">商户核销台</span>
      </div>
      <div v-if="loggedIn && merchantAuth.staff" class="mv-user">
        <span class="mv-merchant">{{ merchantAuth.staff.merchantName }}</span>
        <span class="mv-staff">{{ merchantAuth.staff.name }}</span>
        <button class="btn-ghost btn-sm" @click="logout">退出</button>
      </div>
    </header>

    <main class="mv-main">
      <!-- 未登录：独立于 C 端的商户账号 -->
      <section v-if="!loggedIn" class="mv-login panel">
        <p class="eyebrow">Merchant</p>
        <h1 class="mv-title">商户登录</h1>
        <p class="mv-sub">登录后为顾客核销到店券，记录自动留痕。</p>

        <el-form label-position="top" @submit.prevent="submitLogin">
          <el-form-item label="手机号">
            <el-input v-model="loginForm.phone" maxlength="32" size="large" placeholder="商户账号手机号" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input v-model="loginForm.password" type="password" show-password maxlength="32"
                      size="large" placeholder="密码" @keyup.enter="submitLogin" />
          </el-form-item>
        </el-form>

        <button class="btn-gold mv-submit" :disabled="loggingIn" @click="submitLogin">
          {{ loggingIn ? '登录中…' : '登 录' }}
        </button>

        <p class="mv-demo">演示账号 <b>13800000001</b> / <b>merchant123</b></p>
      </section>

      <!-- 已登录：核销台 -->
      <template v-else>
        <section class="mv-verify panel">
          <p class="eyebrow">Verify</p>
          <h1 class="mv-title">核销到店券</h1>

          <div class="mv-search">
            <el-input :model-value="codeInput" maxlength="8" size="large"
                      placeholder="输入 8 位券码" @update:model-value="onCodeInput"
                      @keyup.enter="preview" />
            <button class="btn-gold mv-search-btn" :disabled="loadingPreview" @click="preview">
              {{ loadingPreview ? '查询中…' : '查 询' }}
            </button>
          </div>
          <p class="mv-hint">查询只读取券信息，不会核销；确认核销后不可撤销。</p>

          <article v-if="current" class="mv-card" :class="{ 'is-used': current.alreadyVerified }">
            <header class="mv-card-head">
              <span class="status-pill" :class="current.alreadyVerified ? 'status-60' : 'status-20'">
                {{ current.alreadyVerified ? '已核销' : '待核销' }}
              </span>
              <span class="mv-code">{{ codeText(current.voucherCode) }}</span>
            </header>

            <h2 class="mv-product">
              {{ current.productTitle }}
              <span class="dim">× {{ current.quantity }}</span>
            </h2>

            <dl class="mv-facts">
              <div>
                <dt>实付</dt>
                <dd class="mv-amount">¥{{ Number(current.payAmount).toFixed(2) }}</dd>
              </div>
              <div>
                <dt>支付时间</dt>
                <dd>{{ fmt(current.paidAt) }}</dd>
              </div>
              <div>
                <dt>核销时间</dt>
                <dd>{{ fmt(current.verifiedAt) }}</dd>
              </div>
            </dl>

            <button v-if="!current.alreadyVerified" class="btn-gold mv-confirm"
                    :disabled="verifying" @click="verify">
              {{ verifying ? '核销中…' : '确认核销' }}
            </button>
            <p v-else class="mv-done">该券已核销，请勿重复使用。</p>
          </article>
        </section>

        <section class="mv-today">
          <div class="mv-today-head">
            <h2 class="mv-today-title">今日核销</h2>
            <span class="dim">{{ today.length }} 笔</span>
            <button class="btn-ghost btn-sm" style="margin-left:auto" @click="loadToday">刷新</button>
          </div>

          <PageState :loading="todayLoading" :empty="!today.length" empty-text="今天还没有核销记录">
            <div class="mv-list">
              <article v-for="r in today" :key="r.orderNo" class="mv-row">
                <div class="mv-row-main">
                  <p class="mv-row-title">{{ r.productTitle }}</p>
                  <p class="mv-row-meta">
                    {{ codeText(r.voucherCode) }} · 数量 {{ r.quantity }} · {{ fmt(r.verifiedAt) }}
                  </p>
                </div>
                <div class="mv-row-side">
                  <span class="mv-row-amount">¥{{ Number(r.payAmount).toFixed(2) }}</span>
                  <span class="status-pill status-60">已核销</span>
                </div>
              </article>
            </div>
          </PageState>
        </section>
      </template>
    </main>
  </div>
</template>

<style scoped>
.mv-shell { min-height: 100vh; display: flex; flex-direction: column; }

.mv-top {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 14px clamp(16px, 4vw, 32px);
  border-bottom: 1px solid var(--line);
  background: rgba(5, 5, 6, .82);
  backdrop-filter: blur(18px) saturate(140%);
}
.mv-brand {
  font-family: var(--font-serif);
  font-size: 16px;
  letter-spacing: .12em;
  white-space: nowrap;
}
.mv-brand-sub {
  margin-left: 10px;
  font-family: var(--font-sans);
  font-size: 11px;
  letter-spacing: .18em;
  color: var(--gold-3);
}
.mv-user { display: flex; align-items: center; gap: 10px; min-width: 0; }
.mv-merchant {
  max-width: 42vw;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  color: var(--text-1);
}
.mv-staff { font-size: 11.5px; color: var(--text-3); white-space: nowrap; }

.mv-main {
  flex: 1;
  width: 100%;
  max-width: 720px;
  margin: 0 auto;
  padding: 30px 20px 80px;
}

.mv-title {
  margin: 14px 0 0;
  font-size: clamp(25px, 5vw, 34px);
  line-height: 1.2;
  letter-spacing: .04em;
}
.mv-sub { margin: 12px 0 26px; font-size: 13px; line-height: 1.9; color: var(--text-2); }

/* ---------- 登录 ---------- */
.mv-login { margin-top: 8vh; padding: 32px clamp(22px, 5vw, 36px) 28px; }
.mv-login .el-form { margin-top: 24px; }
.mv-submit { width: 100%; margin-top: 6px; padding: 13px 22px; }
.mv-demo {
  margin: 18px 0 0;
  font-size: 11.5px;
  letter-spacing: .04em;
  color: var(--text-3);
  text-align: center;
}
.mv-demo b { color: var(--gold-4); font-weight: 500; }

/* ---------- 核销 ---------- */
.mv-verify { padding: 26px clamp(18px, 4vw, 30px) 26px; }
.mv-search { display: flex; gap: 10px; margin-top: 22px; align-items: center; }
.mv-search .el-input { flex: 1; min-width: 0; }
.mv-search-btn { padding: 11px 24px; }
.mv-hint { margin: 12px 0 0; font-size: 11.5px; line-height: 1.8; color: var(--text-3); }

.mv-card {
  margin-top: 22px;
  padding: 20px;
  border: 1px dashed var(--line-2);
  border-radius: var(--r-md);
  background:
    radial-gradient(300px 140px at 100% 0, rgba(217, 182, 78, .10), transparent 70%),
    rgba(255, 255, 255, .015);
}
.mv-card.is-used { border-color: rgba(255, 255, 255, .10); background: rgba(255, 255, 255, .02); }
.mv-card-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.mv-code {
  font-family: ui-monospace, "SFMono-Regular", "Cascadia Mono", Consolas, monospace;
  font-size: 20px;
  letter-spacing: .12em;
  color: var(--gold-4);
  white-space: nowrap;
}
.mv-card.is-used .mv-code { color: var(--text-3); }
.mv-product {
  margin: 16px 0 0;
  font-size: 17px;
  line-height: 1.5;
  letter-spacing: .02em;
}
.mv-facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(130px, 1fr));
  gap: 14px;
  margin: 18px 0 0;
  padding-top: 16px;
  border-top: 1px solid rgba(196, 158, 58, .12);
}
.mv-facts dt { font-size: 10.5px; letter-spacing: .16em; color: var(--text-3); }
.mv-facts dd { margin: 6px 0 0; font-size: 13px; color: var(--text-1); }
.mv-facts .mv-amount { font-family: var(--font-serif); font-size: 21px; color: var(--gold-4); }
.mv-confirm { width: 100%; margin-top: 22px; padding: 13px 22px; }
.mv-done {
  margin: 20px 0 0;
  padding: 12px;
  border-radius: 10px;
  background: rgba(255, 255, 255, .03);
  font-size: 12px;
  letter-spacing: .04em;
  color: var(--text-3);
  text-align: center;
}

/* ---------- 今日记录 ---------- */
.mv-today { margin-top: 34px; }
.mv-today-head { display: flex; align-items: baseline; gap: 12px; margin-bottom: 14px; }
.mv-today-title { margin: 0; font-size: 19px; letter-spacing: .05em; }

.mv-list { display: flex; flex-direction: column; gap: 10px; }
.mv-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 14px 16px;
  border: 1px solid var(--line);
  border-radius: var(--r-md);
  background: linear-gradient(180deg, var(--ink-3), var(--ink-2));
}
.mv-row-main { min-width: 0; }
.mv-row-title {
  margin: 0;
  font-size: 14px;
  line-height: 1.5;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.mv-row-meta {
  margin: 6px 0 0;
  font-size: 11px;
  line-height: 1.6;
  letter-spacing: .03em;
  color: var(--text-3);
  word-break: break-all;
}
.mv-row-side { flex: 0 0 auto; display: flex; flex-direction: column; align-items: flex-end; gap: 7px; }
.mv-row-amount { font-family: var(--font-serif); font-size: 18px; color: var(--gold-4); }

@media (max-width: 520px) {
  .mv-main { padding: 20px 14px 64px; }
  .mv-top { padding: 12px 14px; }
  .mv-brand-sub { display: none; }
  .mv-staff { display: none; }
  .mv-search { flex-direction: column; align-items: stretch; }
  .mv-search-btn { width: 100%; }
  .mv-code { font-size: 18px; }
  .mv-card { padding: 16px; }
  .mv-row { padding: 12px 13px; }
}
</style>
