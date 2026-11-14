<script setup>
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { auth } from '../store/auth'

const route = useRoute()
const router = useRouter()

const mode = ref('login')
const form = ref({ phone: '13800000009', password: '123456', nickname: '' })
const loading = ref(false)

async function submit() {
  if (!/^1[3-9]\d{9}$/.test(form.value.phone)) {
    ElMessage.warning('请输入正确的手机号')
    return
  }
  if (!form.value.password || form.value.password.length < 6) {
    ElMessage.warning('密码至少 6 位')
    return
  }
  loading.value = true
  try {
    const data = mode.value === 'login'
      ? await api.login({ phone: form.value.phone, password: form.value.password })
      : await api.register(form.value)
    auth.login(data)
    ElMessage.success(mode.value === 'login' ? '登录成功' : '注册成功')
    router.replace(route.query.redirect || '/merchants')
  } catch (e) {
    // 错误提示已在 api 层统一处理
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div style="min-height:100vh;display:flex;align-items:center;justify-content:center;background:linear-gradient(135deg,#eef2ff,#f5f7fa)">
    <el-card style="width:380px" shadow="always">
      <div style="text-align:center;margin-bottom:24px">
        <div style="font-size:22px;font-weight:700">本地生活</div>
        <div class="muted" style="margin-top:6px">{{ mode === 'login' ? '登录后即可领券下单' : '注册新账号' }}</div>
      </div>
      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="手机号">
          <el-input v-model="form.phone" placeholder="11 位手机号" maxlength="11" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input v-model="form.password" type="password" show-password placeholder="至少 6 位" @keyup.enter="submit" />
        </el-form-item>
        <el-form-item v-if="mode === 'register'" label="昵称（选填）">
          <el-input v-model="form.nickname" placeholder="怎么称呼你" maxlength="16" />
        </el-form-item>
        <el-button type="primary" style="width:100%" :loading="loading" @click="submit">
          {{ mode === 'login' ? '登录' : '注册并登录' }}
        </el-button>
      </el-form>
      <div style="text-align:center;margin-top:16px">
        <el-button text type="primary" @click="mode = mode === 'login' ? 'register' : 'login'">
          {{ mode === 'login' ? '没有账号？去注册' : '已有账号？去登录' }}
        </el-button>
      </div>
    </el-card>
  </div>
</template>