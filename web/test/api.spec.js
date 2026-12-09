import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('element-plus', () => ({
  ElMessage: { error: vi.fn(), warning: vi.fn(), success: vi.fn() }
}))

import { api, adminApi, streamAgentChat } from '../src/api/index.js'
import { auth } from '../src/store/auth.js'
import { merchantAuth } from '../src/store/merchantAuth.js'
import { adminAuth } from '../src/store/adminAuth.js'

function jsonResponse(payload, status = 200) {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: () => 'application/json' },
    json: async () => payload
  }
}

function blobResponse(blob, filename) {
  return {
    ok: true,
    status: 200,
    headers: {
      get(name) {
        const key = String(name).toLowerCase()
        if (key === 'content-type') {
          return 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
        }
        if (key === 'content-disposition') {
          return `attachment;filename*=UTF-8''${encodeURIComponent(filename)}`
        }
        return null
      }
    },
    json: async () => { throw new Error('not json') },
    blob: async () => blob
  }
}

function stubLocation(pathname) {
  Object.defineProperty(window, 'location', {
    configurable: true,
    value: { pathname, href: '' }
  })
}

let fetchMock

beforeEach(() => {
  localStorage.clear()
  auth.logout()
  merchantAuth.logout()
  adminAuth.logout()
  fetchMock = vi.fn()
  vi.stubGlobal('fetch', fetchMock)
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('request', () => {
  it('成功时返回 data，并带 C 端 token', async () => {
    auth.token = 'user-token'
    fetchMock.mockResolvedValue(jsonResponse({ code: 0, message: 'ok', data: { records: [] } }))

    const data = await api.myOrders({ page: 1 })

    expect(data).toEqual({ records: [] })
    const [url, init] = fetchMock.mock.calls[0]
    expect(url).toBe('/api/orders/mine?page=1')
    expect(init.headers.Authorization).toBe('Bearer user-token')
  })

  it('C 端 401 只清 C 端 token', async () => {
    auth.token = 'u'
    merchantAuth.token = 'm'
    adminAuth.token = 'a'
    fetchMock.mockResolvedValue(jsonResponse({ code: 401, message: '登录已过期' }))

    await expect(api.myOrders({})).rejects.toMatchObject({ code: 401, unauthorized: true })

    expect(auth.token).toBe('')
    expect(merchantAuth.token).toBe('m')
    expect(adminAuth.token).toBe('a')
  })

  it('登录失败 1001 不能清掉已有 token', async () => {
    auth.token = 'u'
    fetchMock.mockResolvedValue(jsonResponse({ code: 1001, message: '账号或密码错误' }))

    await expect(api.login({ phone: 'x', password: 'y' }))
      .rejects.toMatchObject({ code: 1001 })

    expect(auth.token).toBe('u')
  })

  it('业务错误 1000 带上 code 抛出，不清 token', async () => {
    auth.token = 'u'
    fetchMock.mockResolvedValue(jsonResponse({ code: 1000, message: '库存不足' }))

    await expect(api.createOrder({ productId: 1 }))
      .rejects.toMatchObject({ code: 1000, message: '库存不足' })

    expect(auth.token).toBe('u')
  })

  it('网络异常映射成 network', async () => {
    fetchMock.mockRejectedValue(new TypeError('failed'))

    await expect(api.merchants({})).rejects.toMatchObject({ kind: 'network', status: 0 })
  })

  it('查询参数会去掉空值', async () => {
    fetchMock.mockResolvedValue(jsonResponse({ code: 0, data: [] }))

    await api.merchants({ keyword: '面', status: undefined, empty: '', nil: null })

    expect(fetchMock.mock.calls[0][0])
      .toBe('/api/merchants?keyword=' + encodeURIComponent('面'))
  })

  it('管理端 401 只清管理端身份并回登录页', async () => {
    stubLocation('/admin/orders')
    auth.token = 'u'
    merchantAuth.token = 'm'
    adminAuth.token = 'a'
    fetchMock.mockResolvedValue(jsonResponse({ code: 401, message: '登录已过期' }))

    await expect(adminApi.me()).rejects.toMatchObject({ code: 401 })

    expect(adminAuth.token).toBe('')
    expect(auth.token).toBe('u')
    expect(merchantAuth.token).toBe('m')
    expect(window.location.href).toBe('/admin/login')
  })
})

describe('requestBlob', () => {
  it('下载成功时返回 blob 和解码后的文件名', async () => {
    adminAuth.token = 'a'
    const blob = new Blob(['xlsx'])
    fetchMock.mockResolvedValue(blobResponse(blob, '结算 2026.xlsx'))

    const result = await adminApi.downloadSettlementExport('T-1')

    expect(result.filename).toBe('结算 2026.xlsx')
    expect(result.blob).toBe(blob)
    expect(fetchMock.mock.calls[0][0])
      .toBe('/api/admin/settlements/export-tasks/T-1/download')
  })

  it('HTTP 200 但返回 JSON 时按业务错误抛出', async () => {
    adminAuth.token = 'a'
    fetchMock.mockResolvedValue(jsonResponse({ code: 404, message: '任务不存在' }))

    await expect(adminApi.downloadSettlementExport('T-1'))
      .rejects.toMatchObject({ code: 404, message: '任务不存在' })
  })
})

describe('streamAgentChat', () => {
  function sseResponse(chunks) {
    const encoder = new TextEncoder()
    const body = new ReadableStream({
      start(controller) {
        for (const chunk of chunks) controller.enqueue(encoder.encode(chunk))
        controller.close()
      }
    })
    return {
      ok: true,
      status: 200,
      headers: { get: () => 'text/event-stream' },
      body
    }
  }

  it('跨块解析 SSE 事件', async () => {
    auth.token = 'u'
    fetchMock.mockResolvedValue(sseResponse([
      'event: meta\ndata: {"conversationId":1}\n\n',
      'event: message\ndata: {"content":"你',
      '好"}\n\n',
      'event: done\ndata: {}\n\n'
    ]))

    const events = []
    await streamAgentChat({ message: 'hi', onEvent: (e) => events.push(e) })

    expect(events.map((e) => e.event)).toEqual(['meta', 'message', 'done'])
    expect(events[1].data.content).toBe('你好')
    expect(fetchMock.mock.calls[0][1].headers.Authorization).toBe('Bearer u')
  })

  it('非 SSE 的 401 清 C 端 token', async () => {
    auth.token = 'u'
    fetchMock.mockResolvedValue(jsonResponse({ code: 401, message: '登录已过期' }))

    await expect(streamAgentChat({ message: 'hi' }))
      .rejects.toMatchObject({ code: 401, unauthorized: true })

    expect(auth.token).toBe('')
  })

  it('主动中断映射成 AbortError', async () => {
    const aborted = new Error('aborted')
    aborted.name = 'AbortError'
    fetchMock.mockRejectedValue(aborted)

    await expect(streamAgentChat({ message: 'hi', signal: { aborted: true } }))
      .rejects.toMatchObject({ name: 'AbortError', aborted: true })
  })
})
