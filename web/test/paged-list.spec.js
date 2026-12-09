import { describe, expect, it, vi } from 'vitest'
import { fetchAllPages, usePagedList } from '../src/composables/usePagedList.js'

function page(records, pageNo, hasMore, total = records.length) {
  return { records, total, page: pageNo, size: 20, hasMore }
}

describe('usePagedList', () => {
  it('首屏加载第一页', async () => {
    const fetcher = vi.fn().mockResolvedValue(page([{ id: 1 }], 1, false))
    const p = usePagedList(fetcher)

    await p.load(true)

    expect(p.list.value).toEqual([{ id: 1 }])
    expect(p.page.value).toBe(1)
    expect(p.hasMore.value).toBe(false)
    expect(p.loading.value).toBe(false)
    expect(fetcher).toHaveBeenCalledWith(1, 20)
  })

  it('加载更多追加到列表', async () => {
    const fetcher = vi.fn()
      .mockResolvedValueOnce(page([1], 1, true, 2))
      .mockResolvedValueOnce(page([2], 2, false, 2))
    const p = usePagedList(fetcher)

    await p.load(true)
    await p.load(false)

    expect(p.list.value).toEqual([1, 2])
    expect(p.page.value).toBe(2)
    expect(p.hasMore.value).toBe(false)
  })

  it('旧请求迟到不覆盖新结果', async () => {
    let resolveFirst
    const first = new Promise((resolve) => { resolveFirst = resolve })
    const fetcher = vi.fn()
      .mockReturnValueOnce(first)
      .mockResolvedValueOnce(page(['B'], 1, false))
    const p = usePagedList(fetcher)

    const firstLoad = p.load(true)
    const secondLoad = p.load(true)
    await secondLoad
    resolveFirst(page(['A'], 1, false))
    await firstLoad

    expect(p.list.value).toEqual(['B'])
  })

  it('重置先清空列表，失败也不留旧数据', async () => {
    let observed
    const p = usePagedList(vi.fn(async () => {
      observed = [...p.list.value]
      return page([1], 1, false)
    }))

    p.list.value = [{ id: 'old' }]
    await p.load(true)
    expect(observed).toEqual([])

    const failing = usePagedList(vi.fn().mockRejectedValue(new Error('boom')))
    failing.list.value = [{ id: 'old' }]
    await expect(failing.load(true)).rejects.toThrow('boom')
    expect(failing.list.value).toEqual([])
    expect(failing.hasMore.value).toBe(false)
    expect(failing.loading.value).toBe(false)
  })

  it('首屏未完成或没有下一页时忽略加载更多', async () => {
    const fetcher = vi.fn()
    const p = usePagedList(fetcher)

    await p.load(false)
    expect(fetcher).not.toHaveBeenCalled()

    fetcher.mockResolvedValue(page([1], 1, false))
    await p.load(true)
    await p.load(false)
    expect(fetcher).toHaveBeenCalledTimes(1)
  })
})

describe('fetchAllPages', () => {
  it('逐页取齐直到 hasMore=false', async () => {
    const fetcher = vi.fn()
      .mockResolvedValueOnce({ records: [1, 2], hasMore: true })
      .mockResolvedValueOnce({ records: [3], hasMore: false })

    await expect(fetchAllPages(fetcher, 2)).resolves.toEqual([1, 2, 3])
    expect(fetcher).toHaveBeenNthCalledWith(1, 1, 2)
    expect(fetcher).toHaveBeenNthCalledWith(2, 2, 2)
  })

  it('空页立即停止，防止 hasMore 算错时死循环', async () => {
    const fetcher = vi.fn().mockResolvedValue({ records: [], hasMore: true })

    await expect(fetchAllPages(fetcher)).resolves.toEqual([])
    expect(fetcher).toHaveBeenCalledTimes(1)
  })
})
