import { ref } from 'vue'
import { usePagedList } from './usePagedList'

/**
 * 「我的券」的两个服务端查询：可用只看 0，不可用看锁定 1 + 过期 3。
 * 已使用（2）两处都不查——用户列表不展示用过的券，领券计数另走 loadOwned。
 */
export const USABLE_STATUS = '0'
export const UNUSABLE_STATUS = '1,3'

export function useMineCoupons(myCoupons, size = 10) {
  const usable = usePagedList(
    (page, pageSize) => myCoupons({ status: USABLE_STATUS, page, size: pageSize }),
    size
  )
  const unusable = usePagedList(
    (page, pageSize) => myCoupons({ status: UNUSABLE_STATUS, page, size: pageSize }),
    size
  )
  const unusableOpen = ref(false)

  return {
    mine: usable.list,
    mineTotal: usable.total,
    mineHasMore: usable.hasMore,
    mineLoading: usable.loading,
    mineLoadingMore: usable.loadingMore,
    loadMine: usable.load,
    unusable: unusable.list,
    unusableTotal: unusable.total,
    unusableHasMore: unusable.hasMore,
    unusableLoading: unusable.loading,
    unusableLoadingMore: unusable.loadingMore,
    loadUnusable: unusable.load,
    unusableOpen,
    loadAll: () => Promise.all([usable.load(true), unusable.load(true)]),
    toggleUnusable: () => { unusableOpen.value = !unusableOpen.value }
  }
}
