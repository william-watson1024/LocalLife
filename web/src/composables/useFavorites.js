import { reactive } from 'vue'
import { ElMessage } from 'element-plus'
import { favoriteApi } from '../api'

/**
 * 一份页面级收藏状态，targetType 固定为 MERCHANT 或 PRODUCT。
 *
 * 列表用 `loadStatus(ids)` 一次性批量拉取心形状态；点击时先调收藏/取消接口，
 * 成功后再切本地状态并提示——不做乐观更新，避免接口失败时心形和真实数据相反。
 *
 * `seq` 只保护状态拉取：列表快速翻页/切条件时，旧页的 status 响应不能覆盖新页。
 */
export function useFavoriteState(targetType) {
  const states = reactive({})
  const busy = reactive({})
  // 本页内用户已经手动切换过的 id：批量 status 是「进入页面时」的快照，
  // 迟到的响应不能覆盖用户在它之后点出来的结果。
  const touched = new Set()
  let seq = 0

  async function loadStatus(ids) {
    const list = [...new Set((ids || [])
      .map((id) => Number(id))
      .filter((id) => Number.isFinite(id) && id > 0))]
    if (!list.length) return

    const current = ++seq
    try {
      const map = await favoriteApi.status({ targetType, targetIds: list.join(',') })
      if (current !== seq) return
      for (const id of list) {
        if (!touched.has(id)) states[id] = !!map?.[String(id)]
      }
    } catch {
      // 状态是装饰性信息：拉取失败保留「未收藏」外观，列表本身照常展示
    }
  }

  const isFavorite = (id) => !!states[id]

  async function toggle(id) {
    const targetId = Number(id)
    if (!targetId || busy[targetId]) return null
    busy[targetId] = true
    const next = !states[targetId]
    try {
      if (next) await favoriteApi.add({ targetType, targetId })
      else await favoriteApi.remove(targetType, targetId)
      states[targetId] = next
      touched.add(targetId)
      ElMessage.success(next ? '已收藏' : '已取消收藏')
      return next
    } catch {
      // 业务错误已由 request 统一提示
      return null
    } finally {
      busy[targetId] = false
    }
  }

  return { states, busy, loadStatus, isFavorite, toggle }
}
