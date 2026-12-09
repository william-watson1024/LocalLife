import { execFileSync, spawnSync } from 'node:child_process'
import net from 'node:net'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const repoRoot = path.resolve(here, '../..')

async function expectHttp(url, name) {
  let res
  try {
    res = await fetch(url, { signal: AbortSignal.timeout(5000) })
  } catch (e) {
    throw new Error(`${name} 探活失败：${url} 不可访问（${e.message}）`)
  }
  if (!res.ok) throw new Error(`${name} 探活失败：${url} 返回 HTTP ${res.status}`)
  return res
}

function expectTcp(port, name) {
  return new Promise((resolve, reject) => {
    const socket = net.connect({ host: '127.0.0.1', port })
    const timer = setTimeout(() => {
      socket.destroy()
      reject(new Error(`${name} 探活失败：127.0.0.1:${port} 连接超时`))
    }, 3000)
    socket.once('connect', () => {
      clearTimeout(timer)
      socket.destroy()
      resolve()
    })
    socket.once('error', (e) => {
      clearTimeout(timer)
      reject(new Error(`${name} 探活失败：127.0.0.1:${port} ${e.message}`))
    })
  })
}

function expectContainer(name) {
  let state
  try {
    state = execFileSync(
      'docker',
      ['inspect', '--format', '{{.State.Status}}|{{if .State.Health}}{{.State.Health.Status}}{{end}}', name],
      { encoding: 'utf8', timeout: 5000 }
    ).trim()
  } catch (e) {
    throw new Error(`容器 ${name} 读取失败：${e.message}`)
  }
  const [status, health] = state.split('|')
  if (status !== 'running') throw new Error(`容器 ${name} 未运行（${status || 'unknown'}）`)
  if (health && health !== 'healthy') throw new Error(`容器 ${name} 健康检查异常（${health}）`)
}

export default async function globalSetup() {
  const health = await expectHttp('http://127.0.0.1:8080/api/health', '后端 8080')
  const body = await health.json()
  if (body?.code !== 0 || body?.data?.db !== 'UP') {
    throw new Error(`后端 8080 健康检查异常：${JSON.stringify(body)}`)
  }
  await expectHttp('http://127.0.0.1:5173', '前端 5173')
  await expectTcp(8000, 'Agent 服务 8000')

  expectContainer('ll-mysql')
  expectContainer('ll-redis')
  expectContainer('ll-rmq-namesrv')
  expectContainer('ll-rmq-broker')

  const reset = spawnSync(
    'powershell.exe',
    ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', path.join(repoRoot, 'scripts', 'e2e-reset.ps1')],
    { cwd: repoRoot, stdio: 'inherit' }
  )
  if (reset.status !== 0) {
    throw new Error(`scripts/e2e-reset.ps1 执行失败（exit ${reset.status}）`)
  }
}
