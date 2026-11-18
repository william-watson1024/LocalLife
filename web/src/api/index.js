import { ElMessage } from 'element-plus'
import { auth } from '../store/auth'
import { merchantAuth } from '../store/merchantAuth'

const BASE = '/api'

/**
 * token 不传时用 C 端 token，保持原有接口的行为不变；
 * 传了就用传进来的（商户端），并在 401 时走 onUnauthorized。
 */
async function request(path, { method = 'GET', body, silent = false, token, onUnauthorized } = {}) {
  const headers = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const usedToken = token !== undefined ? token : auth.token
  if (usedToken) headers.Authorization = 'Bearer ' + usedToken

  let res
  try {
    res = await fetch(BASE + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) })
  } catch (e) {
    if (!silent) ElMessage.error('网络异常')
    throw new Error('network error')
  }

  let payload = null
  try { payload = await res.json() } catch { /* ignore */ }

  if (!payload) {
    if (!silent) ElMessage.error('服务端返回异常')
    throw new Error('bad response')
  }
  if (payload.code === 401) {
    // 401 现在是「会话失效」；登录凭据错误走 1001，不会再落进这里
    if (onUnauthorized) {
      // 商户接口只清商户 token，不能把用户登录态一起清掉
      onUnauthorized()
      if (!silent) ElMessage.warning(payload.message || '请先登录')
      throw new Error('unauthorized')
    }
    const hadToken = !!auth.token
    auth.logout()
    if (!silent) ElMessage.warning(hadToken ? '登录已过期' : (payload.message || '请先登录'))
    throw new Error('unauthorized')
  }
  if (payload.code !== 0) {
    if (!silent) ElMessage.warning(payload.message || '请求失败')
    const err = new Error(payload.message || 'request failed')
    err.code = payload.code
    throw err
  }
  return payload.data
}

export const api = {
  sliderCaptcha: () => request('/auth/captcha/slider'),
  verifySlider: (d) => request('/auth/captcha/slider/verify', { method: 'POST', body: d }),
  sendSms: (d) => request('/auth/sms/send', { method: 'POST', body: d }),
  register: (d) => request('/auth/register', { method: 'POST', body: d }),
  login: (d) => request('/auth/login', { method: 'POST', body: d }),

  // 列表接口统一返回 { records, total, page, size, hasMore }
  merchants: (params) => request('/merchants?' + qs(params)),
  merchantCategories: () => request('/merchants/categories'),
  merchant: (id) => request('/merchants/' + id),
  merchantProducts: (id, params) => request('/merchants/' + id + '/products?' + qs(params)),

  products: (params) => request('/products?' + qs(params)),
  product: (id) => request('/products/' + id),

  couponTemplates: (params) => request('/coupons/templates?' + qs(params)),
  myCoupons: (params) => request('/coupons/mine?' + qs(params)),
  receiveCoupon: (id) => request('/coupons/' + id + '/receive', { method: 'POST' }),

  myOrders: (params) => request('/orders/mine?' + qs(params)),
  order: (no) => request('/orders/' + no),
  voucher: (no) => request('/orders/' + no + '/voucher', { silent: true }),
  createOrder: (d) => request('/orders', { method: 'POST', body: d }),
  cancelOrder: (no) => request('/orders/' + no + '/cancel', { method: 'POST' }),
  applyRefund: (no) => request('/orders/' + no + '/refund', { method: 'POST' }),

  prepay: (no) => request('/payments/' + no + '/prepay', { method: 'POST' }),
  mockConfirm: (no) => request('/payments/' + no + '/mock-confirm', { method: 'POST' }),
  paymentState: (no) => request('/payments/' + no),

  refunds: (params) => request('/payments/refunds?' + qs(params))
}

/** 商户接口：带商户 token；401 只清商户登录态 */
function merchantRequest(path, opts = {}) {
  return request(path, {
    ...opts,
    token: merchantAuth.token,
    onUnauthorized: () => merchantAuth.logout()
  })
}

export const merchantApi = {
  // 登录本身不带 token：旧 token 过期了也要能重新登
  login: (d) => request('/merchant/auth/login', { method: 'POST', body: d }),
  preview: (code) => merchantRequest('/merchant/verify/' + encodeURIComponent(code)),
  verify: (code) => merchantRequest('/merchant/verify', { method: 'POST', body: { code } }),
  today: () => merchantRequest('/merchant/verifications/today')
}

function clean(obj) {
  const out = {}
  Object.entries(obj || {}).forEach(([k, v]) => {
    if (v !== undefined && v !== null && v !== '') out[k] = v
  })
  return out
}

function qs(params) {
  return new URLSearchParams(clean(params)).toString()
}
