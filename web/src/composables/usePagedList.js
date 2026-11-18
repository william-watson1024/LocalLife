import { ref } from 'vue'

/**
 * 列表页的公共分页状态：首屏 / 重置、加载更多、请求序号。
 *
 * - `load(true)` 回到第一页（搜索、切分类、切 tab 都调它）；
 * - `load(false)` 拉下一页，追加到 list；
 * - `seq` 保证「搜索/切 tab 时旧请求迟到」不会覆盖新结果；
 * - 重置只亮首屏 skeleton，加载更多只 disable 按钮，列表不闪。
 *
 * 两条容易踩的约束：
 * 1. reset 会**先清空** list / page / hasMore 再发请求。首屏失败时旧数据不会挂在新条件下面，
 *    也不会留下一个能继续翻页的 hasMore——那边翻出来的会是新条件的第 N 页，追加到旧列表上。
 * 2. fetcher 必须读「已提交的查询条件」，不能读输入框的实时值。否则会出现
 *    「搜 A 之后把输入框改成 B、没点搜索就点加载更多」→ 请求 B 的第 2 页，接在 A 的第 1 页后面。
 */
export function usePagedList(fetcher, defaultSize = 20) {
  const list = ref([])
  const total = ref(0)
  const page = ref(0)
  const hasMore = ref(false)
  const loading = ref(true)
  const loadingMore = ref(false)
  const size = ref(defaultSize)
  let seq = 0

  async function load(reset = true) {
    // 首屏请求还没回来时不允许追加：追加会拿到「新条件的下一页」，而列表里还是旧数据
    if (!reset && (loading.value || loadingMore.value || !hasMore.value)) return

    const current = ++seq
    if (reset) {
      loading.value = true
      loadingMore.value = false
      list.value = []
      page.value = 0
      total.value = 0
      hasMore.value = false
    } else {
      loadingMore.value = true
    }

    const target = reset ? 1 : page.value + 1

    try {
      const res = await fetcher(target, size.value)
      if (current !== seq) return
      list.value = reset ? res.records : list.value.concat(res.records)
      total.value = res.total
      page.value = res.page
      hasMore.value = res.hasMore
    } finally {
      if (current === seq) {
        loading.value = false
        loadingMore.value = false
      }
    }
  }

  return { list, total, page, hasMore, loading, loadingMore, size, load }
}

/**
 * 把某个列表接口的所有页取齐。
 *
 * 用在「少一页就是错」的地方：结算页可用的券、店内套餐、券模板。
 * 这些列表的 size 上限是 100，但谁也不能保证以后不会超过 100——
 * 只取第一页然后就当完整，属于静默丢数据，比报错更难发现。
 */
export async function fetchAllPages(fetcher, size = 100) {
  const all = []
  for (let page = 1; ; page++) {
    const res = await fetcher(page, size)
    all.push(...(res.records || []))
    // records 为空也停：防止后端 hasMore 算错时死循环
    if (!res.hasMore || !res.records?.length) break
  }
  return all
}
