import { reactive } from 'vue'

const KEY = 'll_token'
const USER_KEY = 'll_user'

function readUser(raw) {
  if (!raw) return null
  try {
    const saved = JSON.parse(raw)
    if (!saved || typeof saved !== 'object') throw new Error('bad user cache')
    return saved
  } catch {
    // 本地缓存坏了就当没登录，别让整个页面白屏
    localStorage.removeItem(USER_KEY)
    return null
  }
}

export const auth = reactive({
  token: localStorage.getItem(KEY) || '',
  user: readUser(localStorage.getItem(USER_KEY)),

  login(data) {
    this.token = data.token
    this.user = { userId: data.userId, nickname: data.nickname, isAdmin: !!data.isAdmin }
    localStorage.setItem(KEY, data.token)
    localStorage.setItem(USER_KEY, JSON.stringify(this.user))
  },

  // 个人中心改昵称后同步顶部导航缓存，避免刷新前还显示旧名字
  updateNickname(nickname) {
    if (!this.user) return
    this.user = { ...this.user, nickname }
    localStorage.setItem(USER_KEY, JSON.stringify(this.user))
  },

  logout() {
    this.token = ''
    this.user = null
    localStorage.removeItem(KEY)
    localStorage.removeItem(USER_KEY)
  }
})