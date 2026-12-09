import { ElMessage } from 'element-plus'
import { auth } from '../store/auth'
import { merchantAuth } from '../store/merchantAuth'
import { adminAuth } from '../store/adminAuth'

const BASE = '/api'

/**
 * 管理端 401：只清管理端登录态，跳管理端登录页。
 * 绝不能清 C 端 auth 或商户 auth —— 三个端是独立会话，管理端过期不应顶掉另外两个。
 * 用 location 而不是反向 import router：api 被路由页面依赖，再 import router
 * 会形成循环依赖，Vite 开发态可能卡住模块初始化。
 */
function onAdminUnauthorized() {
  adminAuth.logout()
  if (window.location.pathname !== '/admin/login') {
    window.location.href = '/admin/login'
  }
}

function makeError(message, status, extra = {}) {
  const err = new Error(message)
  err.status = status
  Object.assign(err, extra)
  return err
}

function abortError() {
  const err = new Error('aborted')
  err.name = 'AbortError'
  err.aborted = true
  return err
}

/**
 * token 不传时用 C 端 token，保持原有接口的行为不变；
 * 传了就用传进来的（商户端），并在 401 时走 onUnauthorized。
 */
async function request(path, { method = 'GET', body, silent = false, token, onUnauthorized } = {}) {
  const headers = {}
  const isForm = typeof FormData !== 'undefined' && body instanceof FormData
  if (body !== undefined && !isForm) headers['Content-Type'] = 'application/json'
  const usedToken = token !== undefined ? token : auth.token
  if (usedToken) headers.Authorization = 'Bearer ' + usedToken

  let res
  try {
    res = await fetch(BASE + path, {
      method,
      headers,
      body: body === undefined ? undefined : (isForm ? body : JSON.stringify(body))
    })
  } catch (e) {
    if (!silent) ElMessage.error('网络异常')
    throw makeError('network error', 0, { kind: 'network' })
  }

  let payload = null
  try { payload = await res.json() } catch { /* ignore */ }

  if (!payload) {
    if (res.status === 401) {
      if (onUnauthorized) {
        onUnauthorized()
        if (!silent) ElMessage.warning('请先登录')
      } else {
        const hadToken = !!auth.token
        auth.logout()
        if (!silent) ElMessage.warning(hadToken ? '登录已过期' : '请先登录')
      }
      throw makeError('unauthorized', 401, { code: 401, unauthorized: true })
    }
    if (!silent) ElMessage.error('服务端返回异常')
    throw makeError('bad response', res.status)
  }
  if (payload.code === 401) {
    // 401 现在是「会话失效」；登录凭据错误走 1001，不会再落进这里
    if (onUnauthorized) {
      // 商户接口只清商户 token，不能把用户登录态一起清掉
      onUnauthorized()
      if (!silent) ElMessage.warning(payload.message || '请先登录')
    } else {
      const hadToken = !!auth.token
      auth.logout()
      if (!silent) ElMessage.warning(hadToken ? '登录已过期' : (payload.message || '请先登录'))
    }
    throw makeError('unauthorized', 401, { code: 401, unauthorized: true })
  }
  if (payload.code !== 0) {
    if (!silent) ElMessage.warning(payload.message || '请求失败')
    throw makeError(payload.message || 'request failed', res.status, { code: payload.code })
  }
  if (!res.ok) {
    if (!silent) ElMessage.warning(payload.message || '请求失败')
    throw makeError(payload.message || 'request failed', res.status, { code: payload.code })
  }
  return payload.data
}

/**
 * 从 Content-Disposition 里取文件名，兼容
 * `attachment;filename*=UTF-8''...` 和 `attachment; filename="..."`
 * 两种写法；取不到时返回空字符串，由调用方给默认文件名。
 */
function filenameFromDisposition(header) {
  if (!header) return ''
  const utf8 = /filename\*=UTF-8''([^;]+)/i.exec(header)
  if (utf8) {
    try { return decodeURIComponent(utf8[1].trim()) } catch { return utf8[1].trim() }
  }
  const plain = /filename="?([^";]+)"?/i.exec(header)
  if (plain) {
    const raw = plain[1].trim()
    try { return decodeURIComponent(raw) } catch { return raw }
  }
  return ''
}

/**
 * 文件下载：导出接口成功时返回 xlsx 二进制，业务失败仍可能是 HTTP 200 + JSON。
 * 所以先看 content-type，失败时按普通响应解析 message；成功时返回 blob 和文件名。
 * token 不传时沿用 C 端 token；管理端导出显式传 admin token 和 onUnauthorized，
 * 401 时只清管理端登录态。
 */
async function requestBlob(path, { token, onUnauthorized } = {}) {
  const headers = {}
  const usedToken = token !== undefined ? token : auth.token
  if (usedToken) headers.Authorization = 'Bearer ' + usedToken

  let res
  try {
    res = await fetch(BASE + path, { headers })
  } catch {
    throw makeError('网络异常，请稍后重试', 0, { kind: 'network' })
  }

  const contentType = res.headers.get('content-type') || ''
  if (!res.ok || contentType.includes('application/json')) {
    let payload = null
    try { payload = await res.json() } catch { /* ignore */ }
    if (res.status === 401 || payload?.code === 401) {
      if (onUnauthorized) onUnauthorized()
      else auth.logout()
      ElMessage.warning('登录已过期')
      throw makeError('unauthorized', 401, { code: 401, unauthorized: true })
    }
    throw makeError(payload?.message || '下载失败', res.status, { code: payload?.code })
  }

  return {
    blob: await res.blob(),
    filename: filenameFromDisposition(res.headers.get('content-disposition'))
  }
}

/** 管理端请求：Bearer 用 admin token；401 只清 adminAuth。 */
function adminRequest(path, opts = {}) {
  return request(path, {
    ...opts,
    token: adminAuth.token,
    onUnauthorized: onAdminUnauthorized
  })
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
  // C 端平台运营位：活动横幅与公告。首页展示用，失败静默，不能挡住商家列表。
  activities: (params, opts = {}) => request('/activities?' + qs(params), {
    silent: !!opts.silent
  }),
  announcements: (params, opts = {}) => request('/announcements?' + qs(params), {
    silent: !!opts.silent
  }),
  couponDetail: (id) => request('/coupons/templates/' + encodeURIComponent(id), { silent: true }),
  myCoupons: (params) => request('/coupons/mine?' + qs(params)),
  receiveCoupon: (id) => request('/coupons/' + id + '/receive', { method: 'POST' }),
  seckillCoupon: (id, requestId) => request('/coupons/' + id + '/seckill', {
    method: 'POST',
    body: { requestId }
  }),
  seckillClaim: (claimId) => request('/coupons/seckill/claims/' + encodeURIComponent(claimId), {
    silent: true
  }),

  myOrders: (params) => request('/orders/mine?' + qs(params)),
  order: (no) => request('/orders/' + no),
  voucher: (no) => {
    const token = auth.token
    return request('/orders/' + encodeURIComponent(no) + '/voucher', {
      silent: true,
      token,
      onUnauthorized: () => { if (auth.token === token) auth.logout() }
    })
  },
  createOrder: (d) => request('/orders', { method: 'POST', body: d }),
  cancelOrder: (no) => request('/orders/' + no + '/cancel', { method: 'POST' }),
  // body 可选：不传时保持旧行为（后端原因默认「其他」）
  applyRefund: (no, body) => request('/orders/' + no + '/refund', { method: 'POST', body }),
  // 售后进度：原因/退款状态/时间线；失败由订单详情页局部提示，不弹全局 toast
  afterSale: (no) => request('/orders/' + encodeURIComponent(no) + '/after-sale', {
    silent: true
  }),

  prepay: (no) => request('/payments/' + no + '/prepay', { method: 'POST' }),
  mockConfirm: (no) => request('/payments/' + no + '/mock-confirm', { method: 'POST' }),
  paymentState: (no) => request('/payments/' + no),

  // 退款查询虽然挂在 /payments 下，但后端要求管理员身份，必须带 admin token
  refunds: (params) => adminRequest('/admin/refunds?' + qs(params)),
  // 退款「需人工」单的人工处理：后端只改该 orderNo 下 status=4 的记录
  resolveRefund: (orderNo) => adminRequest('/admin/refunds/' + encodeURIComponent(orderNo) + '/resolve', {
    method: 'POST'
  }),

  // 平台后台：商家管理（列表 + 启停）
  adminMerchants: (params) => adminRequest('/admin/merchants?' + qs(params)),
  adminUpdateMerchantStatus: (id, status) => adminRequest('/admin/merchants/' + id + '/status', {
    method: 'PATCH',
    body: { status }
  }),
  // 入驻审核：待审列表 + 通过/驳回（remark 会原样展示给商家登录时看）
  adminMerchantAuditPending: (params) => adminRequest('/admin/merchants/audit/pending?' + qs(params)),
  adminMerchantAudit: (id, approved, remark) => adminRequest('/admin/merchants/' + id + '/audit', {
    method: 'POST',
    body: { approved, remark }
  }),

  // 平台后台：商家结算账单（列表 + 手动补生成 + 标记已打款，只记账不划款）
  adminSettlements: (params) => adminRequest('/admin/settlements?' + qs(params)),
  generateSettlements: (date) => adminRequest(
    '/admin/settlements/generate?date=' + encodeURIComponent(date),
    { method: 'POST' }
  ),
  paySettlement: (id) => adminRequest('/admin/settlements/' + id + '/pay', { method: 'POST' }),

  // 平台后台：对账差异（列表 + 人工标记为已处理/忽略）
  adminReconDiffs: (params) => adminRequest('/admin/recon-diffs?' + qs(params)),
  adminUpdateReconDiffStatus: (id, status) => adminRequest('/admin/recon-diffs/' + id + '/status', {
    method: 'PATCH',
    body: { status }
  }),

  // 后台发券失败：列表、KPI、任务详情、失败明细分页与导出
  adminCouponTasks: (params) => adminRequest('/admin/coupon-tasks?' + qs(params)),
  adminCouponTaskStats: (params) => adminRequest('/admin/coupon-tasks/stats?' + qs(params)),
  adminCouponTask: (id) => adminRequest('/admin/coupon-tasks/' + id),
  adminCouponTaskFailures: (id, params) => adminRequest(
    '/admin/coupon-tasks/' + id + '/failures?' + qs(params)
  ),
  adminCouponTaskFailuresCursor: (id, params) => adminRequest(
    '/admin/coupon-tasks/' + id + '/failures/cursor?' + qs(params)
  ),
  adminDownloadCouponTaskFailures: async (id, status) => {
    const query = status === undefined || status === null || status === ''
      ? ''
      : '?status=' + encodeURIComponent(status)
    const headers = adminAuth.token
      ? { Authorization: 'Bearer ' + adminAuth.token }
      : {}
    const res = await fetch(BASE + '/admin/coupon-tasks/' + id + '/failures/export' + query, {
      headers
    })
    const contentType = res.headers.get('content-type') || ''
    // 业务失败也返回 HTTP 200，只是 content-type 变成 JSON，不能直接当 xlsx 下载
    if (!res.ok || contentType.includes('application/json')) {
      let payload = null
      try { payload = await res.json() } catch { /* ignore */ }
      if (res.status === 401 || payload?.code === 401) {
        onAdminUnauthorized()
        throw makeError('登录已过期', 401, { code: 401, unauthorized: true })
      }
      throw makeError(payload?.message || '导出失败', res.status, { code: payload?.code })
    }
    return res.blob()
  },

  // Agent 会话与待确认动作：确认/取消是普通 JSON，不走 SSE。
  agentConversations: (opts = {}) => request('/agent/conversations', { silent: !!opts.silent }),
  agentConversation: (id) => request('/agent/conversations/' + encodeURIComponent(id)),
  agentAction: (id) => request('/agent/actions/' + encodeURIComponent(id), { silent: true }),
  confirmAgentAction: (id) => request('/agent/actions/' + encodeURIComponent(id) + '/confirm', {
    method: 'POST',
    silent: true
  }),
  cancelAgentAction: (id) => request('/agent/actions/' + encodeURIComponent(id) + '/cancel', {
    method: 'POST',
    silent: true
  })
}

/**
 * 个人中心接口：/api/users/** 由 AuthInterceptor 保护，必须带 C 端 token。
 * resetPassword 是公开的找回密码接口（/api/auth/** 已放行），不需要 token。
 * 改密成功不会让其它设备上的旧 token 立即失效，和商户改密一致。
 */
export const userApi = {
  me: () => request('/users/me'),
  updateMe: (d) => request('/users/me', { method: 'PUT', body: d }),
  changePassword: (d) => request('/users/password', { method: 'PUT', body: d }),
  resetPassword: (d) => request('/auth/password/reset', { method: 'POST', body: d })
}

/**
 * 收藏：C 端登录接口，user_id 由后端从 token 取。
 * status 用于列表心形批量回显，失败时不弹全局提示（心形只是装饰状态，不能挡住列表）。
 */
export const favoriteApi = {
  list: (params) => request('/favorites?' + qs(params)),
  status: (params) => request('/favorites/status?' + qs(params), { silent: true }),
  add: (d) => request('/favorites', { method: 'POST', body: d }),
  remove: (targetType, targetId) => request(
    '/favorites/' + encodeURIComponent(targetType) + '/' + encodeURIComponent(targetId),
    { method: 'DELETE' }
  )
}

/**
 * 购物车：C 端登录接口，userId 由后端从 token 取。
 * list 失败要让页面提示（购物车页有本地错误态）；count 被导航角标频繁调用，失败静默。
 */
export const cartApi = {
  list: () => request('/cart'),
  add: (d) => request('/cart/items', { method: 'POST', body: d }),
  update: (productId, quantity) => request(
    '/cart/items/' + encodeURIComponent(productId),
    { method: 'PUT', body: { quantity } }
  ),
  remove: (productId) => request(
    '/cart/items/' + encodeURIComponent(productId),
    { method: 'DELETE' }
  ),
  clear: (merchantId) => request(
    '/cart?merchantId=' + encodeURIComponent(merchantId),
    { method: 'DELETE' }
  ),
  count: () => request('/cart/count', { silent: true })
}

/**
 * 多菜品订单：购物车结算的报价与下单。
 * 原有单菜品接口 api.createOrder / api.order 保持不动，后端两个入口并存。
 * 下单带 expected* 金额，由后端校验「用户看到的金额」和「当前应付金额」是否一致。
 */
export const orderApi = {
  cartQuote: (d) => request('/orders/cart/quote', { method: 'POST', body: d }),
  cartCreate: (d) => request('/orders/cart', { method: 'POST', body: d })
}

/**
 * 售后工单：C 端提交与查看自己的工单，userId 由后端从 token 取。
 * 列表只提供全局分页（没有按订单查询的接口），页面按 orderNo 在前端过滤。
 * createTicket 失败要让人看见（订单/原因校验）；myTickets/ticket 失败由页面局部提示，
 * 不弹全局 toast，避免工单接口异常时打断订单详情里现有的退款/券码区域。
 */
export const afterSaleApi = {
  createTicket: (d) => request('/after-sales/tickets', { method: 'POST', body: d }),
  myTickets: (params) => request('/after-sales/tickets?' + qs(params), { silent: true }),
  ticket: (ticketNo) => request(
    '/after-sales/tickets/' + encodeURIComponent(ticketNo),
    { silent: true }
  )
}

/**
 * 评价：C 端登录接口，user_id 由后端从 token 取。
 * create / merchant 失败要让人看见（「已评价」「核销后才能评价」「商家不存在」）；
 * summary / order 只是列表和详情上的状态回显，失败时静默，由页面自己降级显示。
 */
export const reviewApi = {
  create: (d) => request('/reviews', { method: 'POST', body: d }),
  merchant: (id, params) => request('/reviews/merchant/' + id + '?' + qs(params)),
  summary: (id) => request('/reviews/merchant/' + id + '/summary', { silent: true }),
  order: (orderNo) => request('/reviews/order/' + encodeURIComponent(orderNo), { silent: true })
}

/**
 * 站内通知：C 端登录接口，userId 由后端从 token 取。
 * unreadCount 被 30 秒轮询调用，失败静默（silent），由组件决定是否提示。
 */
export const notificationApi = {
  list: (params) => request('/notifications?' + qs(params)),
  unreadCount: () => request('/notifications/unread-count', { silent: true }),
  read: (id) => request('/notifications/' + encodeURIComponent(id) + '/read', { method: 'POST' }),
  readAll: () => request('/notifications/read-all', { method: 'POST' })
}

/**
 * 管理端接口：全部带 adminAuth 的独立 token（ll_admin_token），不走 C 端 auth。
 * 401 只清管理端登录态并回 /admin/login，C 端和商户端登录态不受影响。
 * 登录接口本身没有管理端 token，用普通 request 并显式清空 token：
 * 既不会误带 C 端 token，也不会在异常响应时把 C 端 auth 清掉。
 * 密码错误、非管理员、限流错误都由登录页内联展示，所以 silent 关掉全局 toast。
 */
export const adminApi = {
  login: (d) => request('/admin/auth/login', {
    method: 'POST',
    body: d,
    silent: true,
    token: '',
    onUnauthorized: () => {}
  }),

  // 这两个接口由页面内联展示错误，关掉全局 toast 避免和页面提示重复
  me: () => adminRequest('/admin/auth/me', { silent: true }),
  changePassword: (d) => adminRequest('/admin/auth/password', {
    method: 'PUT',
    body: d,
    silent: true
  }),

  // 管理员账号（仅超级管理员，后端按角色再校验一次）
  admins: (params) => adminRequest('/admin/admins?' + qs(params)),
  createAdmin: (d) => adminRequest('/admin/admins', { method: 'POST', body: d }),
  updateAdmin: (id, d) => adminRequest('/admin/admins/' + encodeURIComponent(id), {
    method: 'PATCH',
    body: d
  }),
  resetAdminPassword: (id, d) => adminRequest(
    '/admin/admins/' + encodeURIComponent(id) + '/reset-password',
    { method: 'POST', body: d }
  ),

  // 平台券：全平台通用券（merchantId 为空），只有管理端能创建/维护
  platformCoupons: (params) => adminRequest('/admin/coupons?' + qs(params)),
  createPlatformCoupon: (d) => adminRequest('/admin/coupons', { method: 'POST', body: d }),
  updatePlatformCoupon: (id, d) => adminRequest('/admin/coupons/' + encodeURIComponent(id), {
    method: 'PATCH',
    body: d
  }),
  updatePlatformCouponStatus: (id, status) => adminRequest(
    '/admin/coupons/' + encodeURIComponent(id) + '/status',
    { method: 'PATCH', body: { status } }
  ),

  // 平台活动：type 只有 BANNER（首页横幅）和 ACTIVITY（活动位）
  activities: (params) => adminRequest('/admin/activities?' + qs(params)),
  createActivity: (d) => adminRequest('/admin/activities', { method: 'POST', body: d }),
  updateActivity: (id, d) => adminRequest('/admin/activities/' + encodeURIComponent(id), {
    method: 'PATCH',
    body: d
  }),
  updateActivityStatus: (id, status) => adminRequest(
    '/admin/activities/' + encodeURIComponent(id) + '/status',
    { method: 'PATCH', body: { status } }
  ),

  // 平台公告：发布后 C 端首页公告条展示，publishedAt 由后端写入
  announcements: (params) => adminRequest('/admin/announcements?' + qs(params)),
  createAnnouncement: (d) => adminRequest('/admin/announcements', { method: 'POST', body: d }),
  updateAnnouncement: (id, d) => adminRequest(
    '/admin/announcements/' + encodeURIComponent(id),
    { method: 'PATCH', body: d }
  ),
  updateAnnouncementStatus: (id, status) => adminRequest(
    '/admin/announcements/' + encodeURIComponent(id) + '/status',
    { method: 'PATCH', body: { status } }
  ),

  // 管理端看板：totals / today / trend / recentOrders，days 只传 7 或 30
  dashboard: (params) => adminRequest('/admin/dashboard?' + qs(params)),
  // 管理端订单查询：只读列表与详情，不提供退款/关单操作
  orders: (params) => adminRequest('/admin/orders?' + qs(params)),
  orderDetail: (orderNo) => adminRequest('/admin/orders/' + encodeURIComponent(orderNo)),

  // 管理端售后工单：只处理工单状态与回复，不修改订单/退款状态
  afterSaleTickets: (params) => adminRequest('/admin/after-sales/tickets?' + qs(params)),
  afterSaleTicket: (ticketNo) => adminRequest(
    '/admin/after-sales/tickets/' + encodeURIComponent(ticketNo)
  ),
  updateAfterSaleTicket: (ticketNo, d) => adminRequest(
    '/admin/after-sales/tickets/' + encodeURIComponent(ticketNo),
    { method: 'PATCH', body: d }
  ),

  // 管理端用户管理：列表 / 详情 / 启停；管理员账号由后端拒绝禁用
  users: (params) => adminRequest('/admin/users?' + qs(params)),
  userDetail: (id) => adminRequest('/admin/users/' + encodeURIComponent(id)),
  updateUserStatus: (id, status) => adminRequest(
    '/admin/users/' + encodeURIComponent(id) + '/status',
    { method: 'PATCH', body: { status } }
  ),

  // 管理端评价管理：列表 / 隐藏或恢复；隐藏=1，恢复=0，后端重算商家评分
  reviews: (params) => adminRequest('/admin/reviews?' + qs(params)),
  updateReviewStatus: (id, status) => adminRequest(
    '/admin/reviews/' + encodeURIComponent(id) + '/status',
    { method: 'PATCH', body: { status } }
  ),

  // 商家详情与单店佣金率：commissionRate 传 null 表示恢复全局配置
  merchantDetail: (id) => adminRequest('/admin/merchants/' + encodeURIComponent(id)),
  updateMerchantCommission: (id, commissionRate) => adminRequest(
    '/admin/merchants/' + encodeURIComponent(id) + '/commission',
    { method: 'PATCH', body: { commissionRate } }
  ),
  // AdminOrders 的商家下拉历史调用名；与 api.adminMerchants 同一接口
  adminMerchants: (params) => adminRequest('/admin/merchants?' + qs(params)),

  // 操作审计日志：只读分页；from/to 为 yyyy-MM-dd 闭区间，success 传 0/1
  auditLogs: (params) => adminRequest('/admin/audit-logs?' + qs(params)),

  // 结算账单导出：异步任务。创建后轮询状态，完成后再按 taskNo 下载 xlsx
  createSettlementExportTask: (data) => adminRequest('/admin/settlements/export-tasks', {
    method: 'POST',
    body: data
  }),
  // 任务状态查询由页面轮询，失败统一由页面提示：避免每 1.5 秒弹一次全局 toast
  settlementExportTask: (taskNo) => adminRequest(
    '/admin/settlements/export-tasks/' + encodeURIComponent(taskNo),
    { silent: true }
  ),
  // 下载导出结果：带 admin token，返回 { blob, filename }
  downloadSettlementExport: (taskNo) => requestBlob(
    '/admin/settlements/export-tasks/' + encodeURIComponent(taskNo) + '/download',
    { token: adminAuth.token, onUnauthorized: onAdminUnauthorized }
  ),

  // 同步导出：保留给旧页面/脚本兼容，AdminSettlements 已改用上面的异步任务
  exportSettlements: (params) => requestBlob('/admin/settlements/export?' + qs(params), {
    token: adminAuth.token,
    onUnauthorized: onAdminUnauthorized
  }),

  // 批量标记打款：后端返回 { paid, skipped }
  paySettlementsBatch: (ids) => adminRequest('/admin/settlements/pay-batch', {
    method: 'POST',
    body: { ids }
  })
}

/**
 * 商户接口：带商户 token；401 只清商户登录态
 */
function merchantRequest(path, opts = {}) {
  return request(path, {
    ...opts,
    token: merchantAuth.token,
    onUnauthorized: () => merchantAuth.logout()
  })
}

export const merchantApi = {
  // 登录/注册/品类下拉都不带商户 token：还没登录的商家拿不到 token
  login: (d) => request('/merchant/auth/login', { method: 'POST', body: d }),
  register: (d) => request('/merchant/auth/register', { method: 'POST', body: d }),
  // 注册页品类下拉。C 端 /merchants/categories 要 C 端 token，这里用商户侧公开接口
  registerCategories: () => request('/merchant/auth/categories'),
  // 门店资料与开业状态：merchantId 永远由后端从 token 取；openStatus 只允许 1（开业）/ 2（停业）
  profile: () => merchantRequest('/merchant/profile'),
  profileUpdate: (d) => merchantRequest('/merchant/profile', { method: 'PUT', body: d }),
  openStatus: (openStatus) => merchantRequest('/merchant/profile/open-status', {
    method: 'PATCH',
    body: { openStatus }
  }),
  preview: (code) => merchantRequest('/merchant/verify/' + encodeURIComponent(code)),
  verify: (code) => merchantRequest('/merchant/verify', { method: 'POST', body: { code } }),
  today: () => merchantRequest('/merchant/verifications/today'),

  // 商家订单/售后：只读 merchant_order 读模型，merchantId 永远由后端从 token 取
  orders: (params) => merchantRequest('/merchant/orders?' + qs(params)),
  order: (orderNo) => merchantRequest('/merchant/orders/' + encodeURIComponent(orderNo)),

  // 站内通知：店长/店员都可访问；unreadOnly 为 true 时只返回未读
  notifications: (params) => merchantRequest('/merchant/notifications?' + qs(params)),
  unreadCount: () => merchantRequest('/merchant/notifications/unread-count'),
  readNotification: (id) => merchantRequest(
    '/merchant/notifications/' + id + '/read',
    { method: 'POST' }
  ),
  readAllNotifications: () => merchantRequest(
    '/merchant/notifications/read-all',
    { method: 'POST' }
  ),

  // 经营数据（核销口径）：只读核销读模型，merchantId 永远由后端从 token 取
  dashboardOverview: () => merchantRequest('/merchant/dashboard/overview'),
  dashboardVerifications: (params) => merchantRequest(
    '/merchant/dashboard/verifications?' + qs(params)
  ),

  // 结算账单：店长专属（后端 MerchantPermissionInterceptor 按路径兜底），merchantId 由后端从 token 取
  settlements: (params) => merchantRequest('/merchant/settlements?' + qs(params)),
  settlementSummary: () => merchantRequest('/merchant/settlements/summary'),
  // 修改密码：需要商户 token；后端校验旧密码，改完旧 token 在过期前仍有效
  changePassword: (d) => merchantRequest('/merchant/auth/password', { method: 'PUT', body: d }),

  // 店员管理：店长专属（后端 MerchantPermissionInterceptor 按路径兜底）
  staffList: () => merchantRequest('/merchant/staff'),
  createStaff: (d) => merchantRequest('/merchant/staff', { method: 'POST', body: d }),
  updateStaff: (id, d) => merchantRequest('/merchant/staff/' + id, { method: 'PATCH', body: d }),
  resetStaffPassword: (id, d) => merchantRequest(
    '/merchant/staff/' + id + '/reset-password',
    { method: 'POST', body: d }
  ),

  // 商户券管理：merchantId 永远由后端从 token 取
  coupons: (params) => merchantRequest('/merchant/coupons?' + qs(params)),
  createCoupon: (d) => merchantRequest('/merchant/coupons', { method: 'POST', body: d }),
  updateCouponStatus: (id, status) => merchantRequest(
    '/merchant/coupons/' + id + '/status',
    { method: 'PATCH', body: { status } }
  ),

  // 商户菜品管理：merchantId 永远由后端从 token 取；编辑/上下架都带 id + 归属校验
  products: (params) => merchantRequest('/merchant/products?' + qs(params)),
  createProduct: (d) => merchantRequest('/merchant/products', { method: 'POST', body: d }),
  updateProduct: (id, d) => merchantRequest('/merchant/products/' + id, {
    method: 'PUT',
    body: d
  }),
  updateProductStatus: (id, status) => merchantRequest(
    '/merchant/products/' + id + '/status',
    { method: 'PATCH', body: { status } }
  ),

  // 定向发券：Excel 上传用 FormData，request 不会强行加 JSON 头
  couponTasks: (params) => merchantRequest('/merchant/coupon-tasks?' + qs(params)),
  couponTask: (id) => merchantRequest('/merchant/coupon-tasks/' + id),
  createCouponTask: (formData) => merchantRequest('/merchant/coupon-tasks', {
    method: 'POST',
    body: formData
  }),
  cancelCouponTask: (id) => merchantRequest('/merchant/coupon-tasks/' + id + '/cancel', {
    method: 'POST'
  }),
  continueCouponTask: (id) => merchantRequest('/merchant/coupon-tasks/' + id + '/continue', {
    method: 'POST'
  }),
  retryCouponTask: (id) => merchantRequest('/merchant/coupon-tasks/' + id + '/retry-failed', {
    method: 'POST'
  }),
  couponTaskFailures: (id, params) => merchantRequest(
    '/merchant/coupon-tasks/' + id + '/failures?' + qs(params)
  ),
  couponTaskFailuresCursor: (id, params) => merchantRequest(
    '/merchant/coupon-tasks/' + id + '/failures/cursor?' + qs(params)
  ),
  downloadCouponTaskFailures: async (id, status) => {
    const query = status === undefined || status === null || status === ''
      ? ''
      : '?status=' + encodeURIComponent(status)
    const res = await fetch(BASE + '/merchant/coupon-tasks/' + id + '/failures/export' + query, {
      headers: { Authorization: 'Bearer ' + merchantAuth.token }
    })
    const contentType = res.headers.get('content-type') || ''
    if (!res.ok || contentType.includes('application/json')) {
      let payload = null
      try { payload = await res.json() } catch { /* ignore */ }
      throw makeError(payload?.message || '导出失败', res.status)
    }
    return res.blob()
  }
}

/**
 * Agent 聊天流：EventSource 只支持 GET，这里用 fetch + ReadableStream 自己解析 SSE。
 * 返回的 Promise 在流结束（或中断）时 resolve/reject；事件通过 onEvent 回调。
 */
export async function streamAgentChat({ conversationId, message, signal, onEvent } = {}) {
  const headers = { 'Content-Type': 'application/json' }
  if (auth.token) headers.Authorization = 'Bearer ' + auth.token

  const body = { message }
  if (conversationId !== undefined && conversationId !== null) {
    body.conversationId = conversationId
  }

  let res
  try {
    res = await fetch(BASE + '/agent/chat', {
      method: 'POST',
      headers,
      body: JSON.stringify(body),
      signal
    })
  } catch (e) {
    if (signal?.aborted || e?.name === 'AbortError') throw abortError()
    throw makeError('网络异常，请稍后重试', 0, { kind: 'network' })
  }

  if (!res.ok) {
    let payload = null
    try { payload = await res.json() } catch { /* ignore */ }
    if (res.status === 401 || payload?.code === 401) {
      auth.logout()
      throw makeError('登录已过期，请重新登录', 401, { code: 401, unauthorized: true })
    }
    if (res.status === 429) {
      throw makeError('对话过于频繁，请稍后再试', 429, { code: 429 })
    }
    if (res.status === 409) {
      throw makeError(payload?.message || '当前会话正在生成中，请稍后再试', 409, { code: 409 })
    }
    throw makeError(payload?.message || '请求失败，请稍后再试', res.status, {
      code: payload?.code || res.status
    })
  }

  const contentType = res.headers.get('content-type') || ''
  if (!contentType.includes('text/event-stream')) {
    let payload = null
    try { payload = await res.json() } catch { /* ignore */ }
    if (payload?.code === 401) {
      auth.logout()
      throw makeError('登录已过期，请重新登录', 401, { code: 401, unauthorized: true })
    }
    throw makeError(payload?.message || '服务端返回异常', res.status, {
      code: payload?.code || 0
    })
  }
  if (!res.body) throw makeError('服务端没有返回内容', 0, { kind: 'stream' })

  const reader = res.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''

  const dispatch = (block) => {
    let eventName = 'message'
    const dataLines = []
    for (const rawLine of block.split(/\r?\n/)) {
      if (!rawLine || rawLine.startsWith(':')) continue
      const colon = rawLine.indexOf(':')
      const field = colon === -1 ? rawLine : rawLine.slice(0, colon)
      let value = colon === -1 ? '' : rawLine.slice(colon + 1)
      if (value.startsWith(' ')) value = value.slice(1)
      if (field === 'event') eventName = value || 'message'
      else if (field === 'data') dataLines.push(value)
    }
    if (!dataLines.length) return
    let data
    try {
      data = JSON.parse(dataLines.join('\n'))
    } catch {
      throw new Error('SSE 数据格式异常')
    }
    onEvent?.({ event: eventName, data })
  }

  try {
    while (true) {
      const { done, value } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      let match
      while ((match = buffer.match(/\r?\n\r?\n/))) {
        const block = buffer.slice(0, match.index)
        buffer = buffer.slice(match.index + match[0].length)
        if (block.trim()) dispatch(block)
      }
    }
    buffer += decoder.decode()
    if (buffer.trim()) dispatch(buffer)
  } catch (e) {
    if (signal?.aborted || e?.name === 'AbortError') throw abortError()
    if (e?.message === 'SSE 数据格式异常') throw e
    throw makeError('连接中断，可重试', 0, { kind: 'stream' })
  } finally {
    try { reader.releaseLock() } catch { /* ignore */ }
  }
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
