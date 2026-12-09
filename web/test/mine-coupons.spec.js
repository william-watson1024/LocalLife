import { describe, expect, it, vi } from 'vitest'
import { useMineCoupons } from '../src/composables/useMineCoupons.js'

function page(records, pageNo, hasMore, total = records.length) {
  return { records, total, page: pageNo, size: 10, hasMore }
}

describe('useMineCoupons', () => {
  it('可用与不可用分开请求，已使用（2）永远不在查询条件里', async () => {
    const fetcher = vi.fn(async ({ status }) => (
      status === '0'
        ? page([{ id: 1, status: 0 }], 1, false)
        : page([{ id: 2, status: 3 }], 1, false)
    ))
    const state = useMineCoupons(fetcher, 10)

    await state.loadAll()

    const statuses = fetcher.mock.calls.map(([params]) => params.status)
    expect(statuses).toHaveLength(2)
    expect(statuses).toEqual(expect.arrayContaining(['0', '1,3']))
    expect(statuses).not.toContain('2')
    expect(state.mine.value).toEqual([{ id: 1, status: 0 }])
    expect(state.unusable.value).toEqual([{ id: 2, status: 3 }])
    expect(state.mineTotal.value).toBe(1)
    expect(state.unusableTotal.value).toBe(1)
  })

  it('不可用券默认收起，切换后才展开、再切回收起', () => {
    const state = useMineCoupons(vi.fn(), 10)

    expect(state.unusableOpen.value).toBe(false)
    state.toggleUnusable()
    expect(state.unusableOpen.value).toBe(true)
    state.toggleUnusable()
    expect(state.unusableOpen.value).toBe(false)
  })

  it('不可用券加载更多只追加到不可用列表，不碰可用列表', async () => {
    const fetcher = vi.fn(async ({ status, page: pageNo }) => (
      status === '0'
        ? page([{ id: 1, status: 0 }], 1, false)
        : pageNo === 1
          ? page([{ id: 2, status: 1 }], 1, true, 2)
          : page([{ id: 3, status: 3 }], 2, false, 2)
    ))
    const state = useMineCoupons(fetcher, 10)

    await state.loadAll()
    await state.loadUnusable(false)

    expect(state.mine.value).toEqual([{ id: 1, status: 0 }])
    expect(state.unusable.value).toEqual([{ id: 2, status: 1 }, { id: 3, status: 3 }])
  })
})
