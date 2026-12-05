import { reactive } from 'vue'
import { cartApi } from '../api'
import { auth } from './auth'

/**
 * 购物车角标状态：顶部导航、加购入口、购物车页共用同一个计数。
 *
 * - `refresh()` 只在登录后请求 /cart/count；失败静默（角标只是装饰，不能弹全局提示）；
 * - `reset()` 在退出登录时清空，同时让在途请求的结果失效（seq 不再匹配）；
 * - 请求序号保证「刷新期间又加购/退出」时，迟到的旧计数不会覆盖新计数。
 */
export const cart = reactive({
  count: 0,
  seq: 0,

  async refresh() {
    if (!auth.token) {
      this.count = 0
      return
    }
    const seq = ++this.seq
    try {
      const data = await cartApi.count()
      if (seq !== this.seq || !auth.token) return
      this.count = Math.max(0, Number(data?.count) || 0)
    } catch {
      // 计数接口失败不打扰用户，下一次路由切换/加购会再刷
    }
  },

  reset() {
    this.seq += 1
    this.count = 0
  }
})
