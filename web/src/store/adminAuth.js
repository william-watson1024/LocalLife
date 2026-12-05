import { reactive } from 'vue'

// 管理端身份和 C 端 / 商户端完全独立的 key：同一个浏览器可以同时登录三个端，
// 管理端 401 也只清这一份，不会把用户端或商户端顶下线。
const KEY = 'll_admin_token'
const USER_KEY = 'll_admin_user'

// 管理端角色：1 超级管理员、2 运营、3 财务。
// 后端每次请求都会回库校验身份和角色，前端这份只用来收敛入口和 tab。
export const ADMIN_ROLE = {
  SUPER: 1,
  OPERATOR: 2,
  FINANCE: 3
}

export const ADMIN_ROLE_TEXT = {
  [ADMIN_ROLE.SUPER]: '超级管理员',
  [ADMIN_ROLE.OPERATOR]: '运营',
  [ADMIN_ROLE.FINANCE]: '财务'
}

const ADMIN_ROLE_VALUES = Object.values(ADMIN_ROLE)

/** 后端 role 目前是数字；这里兼容字符串 "1"，非法值一律归一成 null。 */
export function normalizeAdminRole(role) {
  const value = Number(role)
  return ADMIN_ROLE_VALUES.includes(value) ? value : null
}

export function isAdminRole(role) {
  return normalizeAdminRole(role) !== null
}

export function adminRoleText(role) {
  return ADMIN_ROLE_TEXT[normalizeAdminRole(role)] || '管理员'
}

function readAdmin(raw) {
  if (!raw) return null
  try {
    const saved = JSON.parse(raw)
    if (!saved || typeof saved !== 'object') throw new Error('bad admin cache')
    return {
      adminId: saved.adminId,
      username: saved.username,
      name: saved.name,
      role: normalizeAdminRole(saved.role)
    }
  } catch {
    // 本地缓存坏了就当没登录，别让整个管理端白屏
    localStorage.removeItem(USER_KEY)
    return null
  }
}

export const adminAuth = reactive({
  token: localStorage.getItem(KEY) || '',
  admin: readAdmin(localStorage.getItem(USER_KEY)),

  /**
   * 登录接口返回 {token, adminId, username, name, role}。
   * 只把管理端字段收进 adminAuth，不写 C 端 auth。
   */
  login(data) {
    this.token = data.token
    this.admin = {
      adminId: data.adminId,
      username: data.username,
      name: data.name,
      role: normalizeAdminRole(data.role)
    }
    localStorage.setItem(KEY, data.token)
    localStorage.setItem(USER_KEY, JSON.stringify(this.admin))
  },

  /**
   * /me 或管理员账号页改完自己的资料后同步缓存，
   * 避免顶栏姓名/角色还停留在登录时那份。
   */
  updateAdmin(data) {
    if (!this.admin || !data) return
    this.admin = {
      adminId: data.adminId !== undefined ? data.adminId : this.admin.adminId,
      username: data.username !== undefined ? data.username : this.admin.username,
      name: data.name !== undefined ? data.name : this.admin.name,
      role: data.role !== undefined ? normalizeAdminRole(data.role) : this.admin.role
    }
    localStorage.setItem(USER_KEY, JSON.stringify(this.admin))
  },

  logout() {
    this.token = ''
    this.admin = null
    localStorage.removeItem(KEY)
    localStorage.removeItem(USER_KEY)
  }
})
