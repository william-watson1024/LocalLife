import { createRouter, createWebHistory } from 'vue-router'
import { auth } from '../store/auth'
import { merchantAuth } from '../store/merchantAuth'
import { adminAuth, isAdminRole, normalizeAdminRole } from '../store/adminAuth'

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
  // 管理端身份只看 adminAuth（ll_admin_token），与 C 端 auth 完全分离。
  { path: '/admin', redirect: '/admin/dashboard' },
  { path: '/admin/login', component: () => import('../views/AdminLogin.vue'), meta: { public: true, adminLogin: true, title: '管理端登录' } },
  // 账号设置：所有管理员都能改自己的密码，不依赖超级管理员权限。
  { path: '/admin/profile', component: () => import('../views/AdminProfile.vue'), meta: { title: '账号设置', admin: true, roles: [1, 2, 3] } },
  // roles：1 超级管理员、2 运营、3 财务；不写 roles 的管理页对三种角色都开放。
  // 具体可见 tab 由 AdminTabs 按同一套角色过滤，守卫负责挡住直接输 URL 的越权访问。
  { path: '/admin/dashboard', component: () => import('../views/AdminDashboard.vue'), meta: { title: '运营看板', admin: true, roles: [1, 2, 3] } },
  { path: '/admin/orders', component: () => import('../views/AdminOrders.vue'), meta: { title: '订单管理', admin: true, roles: [1, 2, 3] } },
  { path: '/admin/users', component: () => import('../views/AdminUsers.vue'), meta: { title: '用户管理', admin: true, roles: [1, 2] } },
  { path: '/admin/after-sales', component: () => import('../views/AdminAfterSales.vue'), meta: { title: '售后工单', admin: true, roles: [1, 2] } },
  { path: '/admin/reviews', component: () => import('../views/AdminReviews.vue'), meta: { title: '评价管理', admin: true, roles: [1, 2] } },
  { path: '/admin/platform-coupons', component: () => import('../views/AdminPlatformCoupons.vue'), meta: { title: '平台券', admin: true, roles: [1, 2] } },
  { path: '/admin/activities', component: () => import('../views/AdminActivities.vue'), meta: { title: '平台活动', admin: true, roles: [1, 2] } },
  { path: '/admin/announcements', component: () => import('../views/AdminAnnouncements.vue'), meta: { title: '平台公告', admin: true, roles: [1, 2] } },
  { path: '/admin/refunds', component: () => import('../views/AdminRefunds.vue'), meta: { title: '退款处理', admin: true, roles: [1, 3] } },
  { path: '/admin/coupon-task-fails', component: () => import('../views/AdminCouponTaskFails.vue'), meta: { title: '发券失败', admin: true, roles: [1, 2] } },
  { path: '/admin/coupon-task-fails/:id', component: () => import('../views/AdminCouponTaskFailDetail.vue'), meta: { title: '发券失败详情', admin: true, roles: [1, 2] } },
  { path: '/admin/merchants', component: () => import('../views/AdminMerchants.vue'), meta: { title: '商家管理', admin: true, roles: [1, 2] } },
  { path: '/admin/merchants/:id', component: () => import('../views/AdminMerchantDetail.vue'), meta: { title: '商家详情', admin: true, roles: [1, 2] } },
  { path: '/admin/recon-diffs', component: () => import('../views/AdminReconDiffs.vue'), meta: { title: '对账差异', admin: true, roles: [1, 3] } },
  { path: '/admin/settlements', component: () => import('../views/AdminSettlements.vue'), meta: { title: '平台结算', admin: true, roles: [1, 3] } },
  { path: '/admin/audit-logs', component: () => import('../views/AdminAuditLogs.vue'), meta: { title: '操作审计', admin: true, roles: [1] } },
  { path: '/admin/admins', component: () => import('../views/AdminAdmins.vue'), meta: { title: '管理员账号', admin: true, roles: [1] } },
  // 商户端独立登录：public 只表示不要求 C 端 token，页面自己判断商户登录态。
  // merchant: true 让 App.vue 隐藏 C 端导航；新增商户页时记得带上这个标记。
  { path: '/merchant/verify', component: () => import('../views/MerchantVerify.vue'), meta: { public: true, merchant: true, title: '商户核销' } },
  { path: '/merchant/orders', component: () => import('../views/MerchantOrders.vue'), meta: { public: true, merchant: true, title: '商户订单' } },
  { path: '/merchant/dashboard', component: () => import('../views/MerchantDashboard.vue'), meta: { public: true, merchant: true, title: '商户经营数据' } },
  { path: '/merchant/settlements', component: () => import('../views/MerchantSettlements.vue'), meta: { public: true, merchant: true, owner: true, title: '商户结算' } },
  { path: '/merchant/register', component: () => import('../views/MerchantRegister.vue'), meta: { public: true, merchant: true, title: '商家入驻' } },
  { path: '/merchant/products', component: () => import('../views/MerchantProducts.vue'), meta: { public: true, merchant: true, title: '本店菜品' } },
  { path: '/merchant/profile', component: () => import('../views/MerchantProfile.vue'), meta: { public: true, merchant: true, owner: true, title: '门店资料' } },
  // 账号设置对所有店员开放：店长和店员都能改自己的密码
  { path: '/merchant/account', component: () => import('../views/MerchantAccount.vue'), meta: { public: true, merchant: true, title: '账号设置' } },
  { path: '/merchant/coupons', component: () => import('../views/MerchantCoupons.vue'), meta: { public: true, merchant: true, title: '商户券管理' } },
  { path: '/merchant/coupon-tasks', component: () => import('../views/MerchantCouponTasks.vue'), meta: { public: true, merchant: true, owner: true, title: '定向发券' } },
  { path: '/merchant/coupon-tasks/:id', component: () => import('../views/MerchantCouponTaskDetail.vue'), meta: { public: true, merchant: true, owner: true, title: '定向发券详情' } },
  { path: '/merchant/staff', component: () => import('../views/MerchantStaff.vue'), meta: { public: true, merchant: true, owner: true, title: '店员管理' } },
  { path: '/:pathMatch(.*)*', redirect: '/merchants' }
]

const router = createRouter({
  history: createWebHistory(),
  routes,
  // 切页默认回到顶部；浏览器前进/后退仍恢复原来的位置。
  // 没有这段的话，从滚到一半的长列表进详情页会停在半截，看起来像页面错位。
  scrollBehavior(to, from, savedPosition) {
    return savedPosition || { top: 0 }
  }
})

router.beforeEach((to) => {
  const isAdminRoute = to.meta.admin === true
  const isAdminLogin = to.meta.adminLogin === true
  const isAdminArea = isAdminRoute || isAdminLogin
  // 管理端身份只看独立的 adminAuth：token 和 admin 资料都必须存在，角色必须是 1/2/3。
  // 旧版 ll_token 里的 isAdmin 不再参与判断，管理员需要重新走 /admin/login。
  const adminRole = normalizeAdminRole(adminAuth.admin?.role)
  const isAdmin = !!adminAuth.token && !!adminAuth.admin && isAdminRole(adminRole)
  // 管理端页面标题与 C 端区分
  document.title = (to.meta.title ? to.meta.title + ' · ' : '')
    + (isAdminRoute ? '本地生活 · 管理端' : '本地生活')

  // 管理端与用户端分离的前端闸门（后端接口还会再校验一次）：
  // ① 已登录管理员访问 /admin/login → 直接进管理台
  if (isAdminLogin) return isAdmin ? { path: '/admin/dashboard' } : true
  if (isAdminRoute) {
    // ② 未登录 / token 不属于管理端 → 管理端登录页，不动 C 端登录态
    if (!isAdmin) return { path: '/admin/login' }
    // ③ 角色不匹配（直接输 URL 的越权访问）→ 回到所有角色都能看的看板
    const allowedRoles = Array.isArray(to.meta.roles) ? to.meta.roles : null
    if (allowedRoles && !allowedRoles.includes(adminRole)) {
      return { path: '/admin/dashboard' }
    }
    // 管理端业务页到此已经完成身份/角色校验，不能再落入下面的 C 端 auth.token 检查：
    // 管理端 token 在 adminAuth，C 端 auth.token 是空的，否则会 /admin/dashboard ↔ /login 死循环。
    return true
  }
  // ④ 管理员访问 C 端页面 → 管理台。商户端是独立身份（meta.merchant），不在此列。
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
