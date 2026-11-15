import { createRouter, createWebHistory } from 'vue-router'
import { auth } from '../store/auth'

const routes = [
  { path: '/', redirect: '/merchants' },
  { path: '/login', component: () => import('../views/Login.vue'), meta: { public: true, title: '登录' } },
  { path: '/merchants', component: () => import('../views/Merchants.vue'), meta: { title: '商家' } },
  { path: '/merchants/:id', component: () => import('../views/MerchantDetail.vue'), meta: { title: '商家详情' } },
  { path: '/products', component: () => import('../views/Products.vue'), meta: { title: '套餐' } },
  { path: '/checkout/:productId', component: () => import('../views/Checkout.vue'), meta: { title: '确认订单' } },
  { path: '/coupons', component: () => import('../views/Coupons.vue'), meta: { title: '优惠券' } },
  { path: '/orders', component: () => import('../views/Orders.vue'), meta: { title: '我的订单' } },
  { path: '/pay/:orderNo', component: () => import('../views/Pay.vue'), meta: { title: '支付' } },
  { path: '/:pathMatch(.*)*', redirect: '/merchants' }
]

const router = createRouter({ history: createWebHistory(), routes })

router.beforeEach((to) => {
  document.title = (to.meta.title ? to.meta.title + ' · ' : '') + '本地生活'
  if (!to.meta.public && !auth.token) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (to.path === '/login' && auth.token) return { path: '/' }
  return true
})

export default router