import { reactive } from 'vue'

const KEY = 'll_token'
const USER_KEY = 'll_user'

const saved = localStorage.getItem(USER_KEY)

export const auth = reactive({
  token: localStorage.getItem(KEY) || '',
  user: saved ? JSON.parse(saved) : null,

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