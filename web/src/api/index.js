import { ElMessage } from 'element-plus'
import { auth } from '../store/auth'

const BASE = '/api'

async function request(path, { method = 'GET', body, silent = false } = {}) {
  const headers = {}
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  if (auth.token) headers.Authorization = 'Bearer ' + auth.token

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

  merchants: (params) => request('/merchants?' + new URLSearchParams(clean(params))),
  merchant: (id) => request('/merchants/' + id),
  merchantProducts: (id) => request('/merchants/' + id + '/products'),

  products: (params) => request('/products?' + new URLSearchParams(clean(params))),
  product: (id) => request('/products/' + id),

  couponTemplates: () => request('/coupons/templates'),
  myCoupons: () => request('/coupons/mine'),
  receiveCoupon: (id) => request('/coupons/' + id + '/receive', { method: 'POST' }),

  myOrders: (status) => request('/orders/mine' + (status ? '?status=' + status : '')),
  order: (no) => request('/orders/' + no),
  voucher: (no) => request('/orders/' + no + '/voucher', { silent: true }),
  createOrder: (d) => request('/orders', { method: 'POST', body: d }),
  cancelOrder: (no) => request('/orders/' + no + '/cancel', { method: 'POST' }),

  prepay: (no) => request('/payments/' + no + '/prepay', { method: 'POST' }),
  mockConfirm: (no) => request('/payments/' + no + '/mock-confirm', { method: 'POST' }),
  paymentState: (no) => request('/payments/' + no),

  refunds: (params) => request('/payments/refunds?' + new URLSearchParams(clean(params)))
}

function clean(obj) {
  const out = {}
  Object.entries(obj || {}).forEach(([k, v]) => {
    if (v !== undefined && v !== null && v !== '') out[k] = v
  })
  return out
}