export const ORDER_STATUS = {
  10: '待支付',
  20: '已支付',
  30: '已取消',
  40: '已超时',
  50: '异常',
  60: '已核销',
  70: '退款中',
  80: '已退款'
}

export const COUPON_STATUS = {
  0: '未使用',
  1: '已锁定',
  2: '已使用',
  3: '已过期'
}

export const CARD_TYPES = [
  'merchants',
  'merchant',
  'products',
  'product',
  'coupons',
  'quote',
  'orders',
  'order',
  'voucherStatus',
  'voucher'
]

const TOOL_LABELS = {
  search_merchants: '正在查商家…',
  get_merchant: '正在查商家详情…',
  search_products: '正在查套餐…',
  get_product: '正在查套餐详情…',
  list_my_coupons: '正在查优惠券…',
  quote_order: '正在算价…',
  list_my_orders: '正在查订单…',
  get_order: '正在查订单详情…',
  get_after_sale: '正在查售后进度…',
  get_voucher_status: '正在查券状态…',
  show_voucher: '正在调出到店券…',
  prepare_order: '正在准备下单…'
}

export function toolRunningLabel(name) {
  return TOOL_LABELS[name] || '正在处理…'
}

export function orderStatusText(status) {
  return ORDER_STATUS[status] || '未知状态'
}

export function couponStatusText(status) {
  return COUPON_STATUS[status] || '未知状态'
}

export function money(value, digits = 2) {
  if (value === null || value === undefined || value === '') return '—'
  const n = Number(value)
  if (!Number.isFinite(n)) return '—'
  return n.toFixed(digits)
}

export function formatTime(value) {
  if (!value) return '—'
  return String(value).replace('T', ' ').slice(0, 16)
}

/** 只接受契约内的卡片类型，其他类型只留下工具 chip，不渲染未知结构。 */
export function makeCard(payload, callId) {
  if (!payload || !CARD_TYPES.includes(payload.type)) return null
  return {
    id: `${callId || 'card'}:${payload.type}`,
    type: payload.type,
    data: payload
  }
}
