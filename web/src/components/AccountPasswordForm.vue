<script setup>
/**
 * 三端共用的「修改密码」表单：字段、校验、按钮、提示完全一致，
 * 只把提交动作交给各端传进来的 submit（userApi / adminApi / merchantApi）。
 */
import { ref } from 'vue'
import { ElMessage } from 'element-plus'

const props = defineProps({
  submit: { type: Function, required: true },
  note: { type: String, default: '修改后其他设备上的旧登录不会立即失效，下次登录请使用新密码。' }
})

const form = ref({ oldPassword: '', newPassword: '', confirmPassword: '' })
const saving = ref(false)
const errorText = ref('')

function validate() {
  const f = form.value
  if (!f.oldPassword) return '请输入原密码'
  if (f.oldPassword.length < 6 || f.oldPassword.length > 32) return '原密码长度为 6-32 位'
  if (!f.newPassword) return '请输入新密码'
  if (f.newPassword.length < 6 || f.newPassword.length > 32) return '新密码长度为 6-32 位'
  if (f.newPassword === f.oldPassword) return '新密码不能与原密码相同'
  if (!f.confirmPassword) return '请再次输入新密码'
  if (f.newPassword !== f.confirmPassword) return '两次输入的新密码不一致'
  return ''
}

async function handleSubmit() {
  if (saving.value) return
  errorText.value = ''
  const error = validate()
  if (error) return ElMessage.warning(error)

  saving.value = true
  try {
    await props.submit({ oldPassword: form.value.oldPassword, newPassword: form.value.newPassword })
    form.value = { oldPassword: '', newPassword: '', confirmPassword: '' }
    ElMessage.success('密码已修改，下次登录请使用新密码')
  } catch (e) {
    // 业务错误已由请求层提示；网络错误在表单里补一行，避免只闪一个 toast
    if (e?.kind === 'network') errorText.value = '网络异常，请稍后重试'
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <form class="acc-pw" @submit.prevent="handleSubmit">
    <el-form label-position="top">
      <el-form-item label="原密码">
        <el-input v-model="form.oldPassword" type="password" show-password maxlength="32"
                  size="large" autocomplete="current-password" placeholder="请输入当前密码" />
      </el-form-item>
      <el-form-item label="新密码">
        <el-input v-model="form.newPassword" type="password" show-password maxlength="32"
                  size="large" autocomplete="new-password" placeholder="6-32 位字符" />
      </el-form-item>
      <el-form-item label="确认新密码">
        <el-input v-model="form.confirmPassword" type="password" show-password maxlength="32"
                  size="large" autocomplete="new-password" placeholder="再次输入新密码"
                  @keyup.enter="handleSubmit" />
      </el-form-item>
    </el-form>

    <p v-if="errorText" class="acc-pw-error">{{ errorText }}</p>
    <p v-if="note" class="acc-pw-note">{{ note }}</p>

    <div class="acc-pw-actions">
      <button class="btn-primary" type="submit" :disabled="saving">
        {{ saving ? '提交中…' : '保存新密码' }}
      </button>
    </div>
  </form>
</template>

<style scoped>
.acc-pw :deep(.el-form-item) { margin-bottom: 18px; }
.acc-pw :deep(.el-form-item__label) {
  padding-bottom: 6px;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.6;
  color: var(--ink-soft);
}
.acc-pw :deep(.el-input__wrapper) { min-height: 46px; padding: 0 12px; }

.acc-pw-error {
  margin: 0 0 14px;
  padding: 10px 14px;
  border: 2px solid var(--danger);
  font-size: 14px;
  line-height: 1.6;
  color: var(--danger);
}
.acc-pw-note {
  margin: 0;
  padding-top: 16px;
  border-top: 1.5px solid var(--line);
  font-size: 13px;
  line-height: 1.8;
  color: var(--ink-mute);
}
.acc-pw-actions { display: flex; justify-content: flex-end; margin-top: 20px; }
</style>
