import { createRouter, createWebHistory } from 'vue-router'
import { auth } from '../store/auth'
import { merchantAuth } from '../store/merchantAuth'

const routes = [
  { path: '/', redirect: '/merchants' },
  { path: '/login', component: () => import('../views/Login.vue'), meta: { public: true, title: '登录' } },
  // 找回密码是公开页：未登录也要能进来；页面内发短信仍需滑块验证
  { path: '/reset-password', component: () => import('../views/ResetPassword.vue'), meta: { public: true, title: '找回密码' } },
  { path: '/merchants', component: () => import('../views/Merchants.vue'), meta: { title: '商家' } },
  { path: '/merchants/:id', component: () => import('../views/MerchantDetail.vue'), meta: { title: '商家详情' } },
  { path: '/products', component: () => import('../views/Products.vue'), meta: { title: '套餐' } },
  { path: '/checkout/:productId', component: () => import('../views/Checkout.vue'), meta: { title: '确认订单' } },
  { path: '/checkout/cart/:merchantId', component: () => import('../views/CartCheckout.vue'), meta: { title: '确认订单' } },
  { path: '/cart', component: () => import('../views/Cart.vue'), meta: { title: '购物车' } },
  { path: '/coupons', component: () => import('../views/Coupons.vue'), meta: { title: '优惠券' } },
  { path: '/coupons/:id', name: 'coupon-detail', component: () => import('../views/CouponDetail.vue'), meta: { title: '秒杀券活动' } },
  { path: '/orders', component: () => import('../views/Orders.vue'), meta: { title: '我的订单' } },
  { path: '/favorites', component: () => import('../views/Favorites.vue'), meta: { title: '我的收藏' } },
  { path: '/profile', component: () => import('../views/Profile.vue'), meta: { title: '我的' } },
  { path: '/pay/:orderNo', component: () => import('../views/Pay.vue'), meta: { title: '支付' } },
  // 管理端独立入口：登录页不挂 AdminHeader，也不要求 C 端 token（public）。
  // adminLogin 只用于 App.vue / 守卫识别「这是管理端登录页」，不标记 admin 业务权限。
  { path: '/admin', redirect: '/admin/dashboard' },
  { path: '/admin/login', component: () => import('../views/AdminLogin.vue'), meta: { public: true, adminLogin: true, title: '管理端登录' } },
  { path: '/admin/dashboard', component: () => import('../views/AdminDashboard.vue'), meta: { title: '运营看板', admin: true } },
  { path: '/admin/orders', component: () => import('../views/AdminOrders.vue'), meta: { title: '订单管理', admin: true } },
  { path: '/admin/users', component: () => import('../views/AdminUsers.vue'), meta: { title: '用户管理', admin: true } },
  { path: '/admin/reviews', component: () => import('../views/AdminReviews.vue'), meta: { title: '评价管理', admin: true } },
  { path: '/admin/refunds', component: () => import('../views/AdminRefunds.vue'), meta: { title: '退款处理', admin: true } },
  { path: '/admin/coupon-task-fails', component: () => import('../views/AdminCouponTaskFails.vue'), meta: { title: '发券失败', admin: true } },
  { path: '/admin/coupon-task-fails/:id', component: () => import('../views/AdminCouponTaskFailDetail.vue'), meta: { title: '发券失败详情', admin: true } },
  { path: '/admin/merchants', component: () => import('../views/AdminMerchants.vue'), meta: { title: '商家管理', admin: true } },
  { path: '/admin/merchants/:id', component: () => import('../views/AdminMerchantDetail.vue'), meta: { title: '商家详情', admin: true } },
  { path: '/admin/recon-diffs', component: () => import('../views/AdminReconDiffs.vue'), meta: { title: '对账差异', admin: true } },
  { path: '/admin/settlements', component: () => import('../views/AdminSettlements.vue'), meta: { title: '平台结算', admin: true } },
  { path: '/admin/audit-logs', component: () => import('../views/AdminAuditLogs.vue'), meta: { title: '操作审计', admin: true } },
  // 商户端独立登录：public 只表示不要求 C 端 token，页面自己判断商户登录态。
  // merchant: true 让 App.vue 隐藏 C 端导航；新增商户页时记得带上这个标记。
  { path: '/merchant/verify', component: () => import('../views/MerchantVerify.vue'), meta: { public: true, merchant: true, title: '商户核销' } },
  { path: '/merchant/orders', component: () => import('../views/MerchantOrders.vue'), meta: { public: true, merchant: true, title: '商户订单' } },
  { path: '/merchant/dashboard', component: () => import('../views/MerchantDashboard.vue'), meta: { public: true, merchant: true, title: '商户经营数据' } },
  { path: '/merchant/settlements', component: () => import('../views/MerchantSettlements.vue'), meta: { public: true, merchant: true, owner: true, title: '商户结算' } },
  { path: '/merchant/register', component: () => import('../views/MerchantRegister.vue'), meta: { public: true, merchant: true, title: '商家入驻' } },
  { path: '/merchant/products', component: () => import('../views/MerchantProducts.vue'), meta: { public: true, merchant: true, title: '本店菜品' } },
  { path: '/merchant/profile', component: () => import('../views/MerchantProfile.vue'), meta: { public: true, merchant: true, owner: true, title: '门店资料' } },
  { path: '/merchant/coupons', component: () => import('../views/MerchantCoupons.vue'), meta: { public: true, merchant: true, title: '商户券管理' } },
  { path: '/merchant/coupon-tasks', component: () => import('../views/MerchantCouponTasks.vue'), meta: { public: true, merchant: true, owner: true, title: '定向发券' } },
  { path: '/merchant/coupon-tasks/:id', component: () => import('../views/MerchantCouponTaskDetail.vue'), meta: { public: true, merchant: true, owner: true, title: '定向发券详情' } },
  { path: '/merchant/staff', component: () => import('../views/MerchantStaff.vue'), meta: { public: true, merchant: true, owner: true, title: '店员管理' } },
  { path: '/:pathMatch(.*)*', redirect: '/merchants' }
]

const router = createRouter({ history: createWebHistory(), routes })

router.beforeEach((to) => {
  const isAdminRoute = to.meta.admin === true
  const isAdminLogin = to.meta.adminLogin === true
  const isAdminArea = isAdminRoute || isAdminLogin
  // 管理端身份以「有 token + 缓存里的 isAdmin」为准：只有 isAdmin 没 token 是脏缓存，
  // 不能当成已登录管理员，否则会在 /admin/** 和 /login 之间来回重定向。
  const isAdmin = !!auth.token && auth.user?.isAdmin === true
  // 管理端页面标题与 C 端区分
  document.title = (to.meta.title ? to.meta.title + ' · ' : '')
    + (isAdminRoute ? '本地生活 · 管理端' : '本地生活')

  // 管理端与用户端分离的前端闸门（后端接口还会再校验一次）：
  // ① 已登录管理员访问 /admin/login → 直接进管理台
  if (isAdminLogin && isAdmin) return { path: '/admin/dashboard' }
  // ② 非管理员（含未登录、普通用户）访问 /admin/** → 管理端登录页；
  //    普通用户可以停在 /admin/login 尝试，提交时由后端拒绝。
  if (isAdminRoute && !isAdmin) return { path: '/admin/login' }
  // ③ 管理员访问 C 端页面 → 管理台。商户端是独立身份（meta.merchant），不在此列。
  if (isAdmin && !isAdminArea && !to.meta.merchant) return { path: '/admin/dashboard' }

  if (!to.meta.public && !auth.token) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  // 店长专属页面：店员（或本地缓存里还没有 role 的旧登录态）退回核销台。
  // 和 MerchantShell 的导航过滤保持一致，后端 MerchantPermissionInterceptor 还会再校验。
  if (to.meta.owner && merchantAuth.staff?.role !== 1) return { path: '/merchant/verify' }
  if (to.path === '/login' && auth.token) return { path: '/' }
  return true
})

export default router
