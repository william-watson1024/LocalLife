import { reactive } from 'vue'

// 和 C 端 store/auth.js 完全独立的 key：同一浏览器可以同时登录用户和商户，互不顶掉
const KEY = 'll_merchant_token'
const USER_KEY = 'll_merchant_user'

function readStaff(raw) {
  if (!raw) return null
  try {
    return JSON.parse(raw)
  } catch {
    // 本地缓存坏了就当没登录，别让整个页面白屏
    localStorage.removeItem(USER_KEY)
    return null
  }
}

export const merchantAuth = reactive({
  token: localStorage.getItem(KEY) || '',
  staff: readStaff(localStorage.getItem(USER_KEY)),

  login(data) {
    this.token = data.token
    this.staff = {
      staffId: data.staffId,
      merchantId: data.merchantId,
      merchantName: data.merchantName,
      name: data.name,
      // 1 店长 / 2 店员：后端每次请求都会回库校验，前端只用来收敛入口
      role: data.role
    }
    localStorage.setItem(KEY, data.token)
    localStorage.setItem(USER_KEY, JSON.stringify(this.staff))
  },

  logout() {
    this.token = ''
    this.staff = null
    localStorage.removeItem(KEY)
    localStorage.removeItem(USER_KEY)
  }
})
