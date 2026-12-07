<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { merchantApi } from '../api'

const props = defineProps({ modelValue: Boolean })
const emit = defineEmits(['update:modelValue'])

// 弹窗开关由父组件持有：header 里的按钮只管把 true 传进来
const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v)
})

const formRef = ref(null)
const form = ref({ oldPassword: '', newPassword: '', confirmPassword: '' })
const submitting = ref(false)

const rules = {
  oldPassword: [
    { required: true, message: '请输入原密码', trigger: 'blur' },
    { min: 6, max: 32, message: '密码长度为 6-32 位', trigger: 'blur' }
  ],
  newPassword: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 6, max: 32, message: '密码长度为 6-32 位', trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, message: '请再次输入新密码', trigger: 'blur' },
    {
      validator: (rule, value, callback) => {
        if (value !== form.value.newPassword) callback(new Error('两次输入的新密码不一致'))
        else callback()
      },
      trigger: 'blur'
    }
  ]
}

// 每次打开都清空：关闭后表单里不该留着上次输入的密码
watch(visible, (open) => {
  if (!open) return
  form.value = { oldPassword: '', newPassword: '', confirmPassword: '' }
  formRef.value?.clearValidate()
})

function cancel() {
  visible.value = false
}

async function submit() {
  const ok = await formRef.value?.validate().catch(() => false)
  if (!ok) return

  submitting.value = true
  try {
    await merchantApi.changePassword({
      oldPassword: form.value.oldPassword,
      newPassword: form.value.newPassword
    })
    ElMessage.success('密码已修改，下次登录请使用新密码')
    visible.value = false
  } catch {
    // 请求层已经按后端业务码提示过错误，这里保持弹窗打开让用户重试
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <el-dialog v-model="visible" title="修改密码" width="min(420px, 92vw)" :close-on-click-modal="false">
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top"
             class="mv-pw-form" @submit.prevent="submit">
      <el-form-item label="原密码" prop="oldPassword">
        <el-input v-model="form.oldPassword" type="password" show-password maxlength="32"
                  placeholder="请输入当前密码" autocomplete="current-password" />
      </el-form-item>
      <el-form-item label="新密码" prop="newPassword">
        <el-input v-model="form.newPassword" type="password" show-password maxlength="32"
                  placeholder="6-32 位字符" autocomplete="new-password" />
      </el-form-item>
      <el-form-item label="确认新密码" prop="confirmPassword">
        <el-input v-model="form.confirmPassword" type="password" show-password maxlength="32"
                  placeholder="再次输入新密码" autocomplete="new-password" />
      </el-form-item>
    </el-form>

    <p class="mv-pw-note">
      修改后其他设备上的旧登录不会立即失效，下次登录请使用新密码。
    </p>

    <template #footer>
      <div class="mv-pw-foot">
        <button type="button" class="btn-ghost" @click="cancel">取消</button>
        <button type="button" class="btn-primary" :disabled="submitting" @click="submit">
          {{ submitting ? '提交中…' : '确认修改' }}
        </button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.mv-pw-form :deep(.el-form-item) { margin-bottom: 20px; }
.mv-pw-form :deep(.el-form-item__label) {
  padding-bottom: 8px;
  font-size: 14px;
  font-weight: 700;
  line-height: 1.5;
  color: var(--ink);
}
.mv-pw-form :deep(.el-input__wrapper) { min-height: 44px; }

.mv-pw-note {
  margin: 4px 0 0;
  padding-top: 16px;
  border-top: 1.5px solid var(--line);
  font-size: 14px;
  line-height: 1.8;
  color: var(--ink-mute);
}

.mv-pw-foot {
  display: flex;
  justify-content: flex-end;
  gap: 12px;
}
</style>
