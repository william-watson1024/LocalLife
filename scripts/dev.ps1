# 本地开发编排脚本：Makefile 的每个目标最终都落到这里。
#   .\scripts\dev.ps1 up      等价于 make
#   .\scripts\dev.ps1 help    目标列表
#
# PS 5.1 的三条约定（踩过的坑，别改）：
# 1) 本文件必须 UTF-8 with BOM。无 BOM 的 UTF-8 会被当成 GBK 读，中文注释会拆坏语法。
# 2) 不设 $ErrorActionPreference = 'Stop'。mvn / npm / docker 把正常进度写 stderr，
#    Stop 模式下会被当成 NativeCommandError 直接中断；退出码逐条显式检查。
# 3) 长驻进程（后端 / Agent / 前端）各自开窗口，本脚本只负责拉起和等健康检查。

param(
    [Parameter(Position = 0)]
    [string]$Command = 'help'
)

$ErrorActionPreference = 'Continue'

$RepoRoot = Split-Path -Parent $PSScriptRoot
$PidFile = Join-Path $RepoRoot 'target\dev\pids.json'
$JarPath = Join-Path $RepoRoot 'target\locallife-server-0.1.0.jar'

$Services = @(
    [pscustomobject]@{ Name = 'backend'; Label = '后端'; Port = 8080; Action = '_backend'; Url = 'http://127.0.0.1:8080/api/health'; Timeout = 180 }
    [pscustomobject]@{ Name = 'agent'; Label = 'Agent'; Port = 8000; Action = '_agent'; Url = 'http://127.0.0.1:8000/api/agent/health'; Timeout = 120 }
    [pscustomobject]@{ Name = 'web'; Label = '前端'; Port = 5173; Action = '_web'; Url = 'http://127.0.0.1:5173/'; Timeout = 120 }
)

# ---------------- 输出 ----------------

function Write-Step([string]$Text) {
    Write-Host "`n=== $Text ===" -ForegroundColor Cyan
}

function Write-Ok([string]$Text) {
    Write-Host "  [ok] $Text" -ForegroundColor Green
}

function Write-Warn([string]$Text) {
    Write-Host "  [!] $Text" -ForegroundColor Yellow
}

function Fail([string]$Text) {
    Write-Host "  [x] $Text" -ForegroundColor Red
    exit 1
}

# ---------------- 环境探测 ----------------

# 读 JDK 目录下的 release 文件拿大版本：纯文本，不碰 java -version（它走 stderr）。
function Get-JdkMajor([string]$Path) {
    $release = Join-Path $Path 'release'
    if (-not (Test-Path $release)) { return $null }
    $line = Get-Content $release | Where-Object { $_ -match '^JAVA_VERSION="(\d+)' } | Select-Object -First 1
    if (-not $line) { return $null }
    return [int]([regex]::Match($line, '^JAVA_VERSION="(\d+)').Groups[1].Value)
}

# 顺序和 run.ps1 一致：JAVA_HOME -> ~\.jdks 里带 21 的目录。
# 本机默认 JAVA_HOME 是 JDK 8，所以必须校验版本，不能直接用。
function Resolve-Jdk21 {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($env:JAVA_HOME) { $candidates.Add($env:JAVA_HOME) }

    $ideaJdks = Join-Path $env:USERPROFILE '.jdks'
    if (Test-Path $ideaJdks) {
        Get-ChildItem $ideaJdks -Directory |
            Where-Object { $_.Name -match '21' } |
            Sort-Object Name -Descending |
            ForEach-Object { $candidates.Add($_.FullName) }
    }

    foreach ($jdk in $candidates) {
        if (-not $jdk) { continue }
        if (-not (Test-Path (Join-Path $jdk 'bin\javac.exe'))) { continue }
        if ((Get-JdkMajor $jdk) -eq 21) { return $jdk }
    }
    return $null
}

# 坑：docker info --format 在服务端连不上时也返回 0（只打了客户端信息），
# 必须用不带 --format 的 docker info 看退出码。
function Test-Docker {
    $null = & docker info 2>&1
    return ($LASTEXITCODE -eq 0)
}

function Get-PortOwner([int]$Port) {
    $conn = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $conn) { return $null }
    $proc = Get-Process -Id $conn.OwningProcess -ErrorAction SilentlyContinue
    $name = if ($proc) { $proc.ProcessName } else { '?' }
    return [pscustomobject]@{ Port = $Port; Pid = $conn.OwningProcess; Name = $name }
}

# ---------------- 等待 ----------------

function Wait-Http([string]$Url, [int]$TimeoutSec) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        try {
            $resp = Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 3
            if ($resp.StatusCode -ge 200 -and $resp.StatusCode -lt 500) { return $true }
        } catch {
            # 还没起来，继续等
        }
        Start-Sleep -Seconds 2
    }
    return $false
}

# /api/health 不只看进程：db 不是 UP 时后端所有接口都会 500，这里要等到 UP 才算起来。
# 分片库缺失时 db 就是 DOWN，早点失败比让前端报一屏 500 强。
function Wait-BackendDb([int]$TimeoutSec) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        try {
            $resp = Invoke-WebRequest -Uri 'http://127.0.0.1:8080/api/health' -UseBasicParsing -TimeoutSec 5
            $health = $resp.Content | ConvertFrom-Json
            if ($health.data.db -eq 'UP') { return $true }
        } catch {
            # 还在初始化连接池，继续等
        }
        Start-Sleep -Seconds 2
    }
    return $false
}

function Wait-ContainerHealthy([string]$Name, [int]$TimeoutSec) {
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        $status = ''
        try {
            $status = (& docker inspect --format '{{.State.Health.Status}}' $Name 2>$null | Out-String).Trim()
        } catch {
            $status = ''
        }
        if ($status -eq 'healthy') { return $true }
        Start-Sleep -Seconds 2
    }
    return $false
}

# ---------------- 进程记录 ----------------
# 一行一条：name|pid|startedAt。
# 不用 JSON：PowerShell 5.1 的 ConvertTo-Json 对单元素数组、混合数组的处理很坑，
# 之前就写出过 {"value": [...], "Count": n} 这种嵌套结构，读回来直接坏掉。

function Read-Pids {
    $items = @()
    if (-not (Test-Path $PidFile)) { return $items }
    foreach ($line in (Get-Content $PidFile -ErrorAction SilentlyContinue)) {
        if (-not $line) { continue }
        $parts = $line -split '\|'
        if ($parts.Count -ne 3) { continue }
        $procId = 0
        if (-not [int]::TryParse($parts[1], [ref]$procId)) { continue }
        $items += [pscustomobject]@{ Name = $parts[0]; Pid = $procId; StartedAt = $parts[2] }
    }
    return $items
}

function Save-Pids($List) {
    $items = @(@($List) | Where-Object { $_ })
    if ($items.Count -eq 0) {
        Remove-Item $PidFile -Force -ErrorAction SilentlyContinue
        return
    }
    $dir = Split-Path -Parent $PidFile
    if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
    $lines = @($items | ForEach-Object { '{0}|{1}|{2}' -f $_.Name, $_.Pid, $_.StartedAt })
    Set-Content -Path $PidFile -Value $lines -Encoding ASCII
}

function Add-Pid([string]$Name, [int]$ProcessId) {
    $items = @(Read-Pids | Where-Object { $_ -and $_.Name -ne $Name })
    $items += [pscustomobject]@{
        Name      = $Name
        Pid       = $ProcessId
        StartedAt = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss')
    }
    Save-Pids $items
}

# ---------------- 构建 ----------------

# Windows 上有个坑：java -jar 打开着的 jar，能写不能改名/删除，
# spring-boot:repackage 最后要把 jar 改成 jar.original，就会报 Unable to rename。
# 所以构建前先探一下，别等 mvn 跑到一半才失败。
function Test-JarLocked {
    if (-not (Test-Path $JarPath)) { return $false }
    try {
        $stream = [System.IO.File]::Open($JarPath, 'Open', 'ReadWrite', 'None')
        $stream.Close()
        return $false
    } catch {
        return $true
    }
}

function Invoke-Build {
    $jdk = Resolve-Jdk21
    if (-not $jdk) { Fail '找不到 JDK 21：请把 JDK 21 放进 JAVA_HOME 或 ~\.jdks' }
    $env:JAVA_HOME = $jdk
    $env:PATH = "$jdk\bin;$env:PATH"
    Write-Host "  JAVA_HOME = $jdk"

    $mvn = (Get-Command mvn.cmd -ErrorAction SilentlyContinue)
    if (-not $mvn) { $mvn = (Get-Command mvn -ErrorAction SilentlyContinue) }
    if (-not $mvn) { Fail '找不到 mvn：把 Maven 的 bin 目录加进 PATH' }

    if (Test-JarLocked) {
        $owner = Get-PortOwner 8080
        $who = if ($owner) { "（8080 上的 pid $($owner.Pid)）" } else { '' }
        Fail "jar 正被运行中的后端打开$who，Windows 下改不了名。先停掉它（make stop，或手工结束），再构建"
    }

    Write-Step '构建后端 jar'
    Push-Location $RepoRoot
    & $mvn.Source -B -DskipTests package
    $code = $LASTEXITCODE
    Pop-Location
    if ($code -ne 0) { Fail "构建失败（mvn 退出码 $code）" }
    if (-not (Test-Path $JarPath)) { Fail "构建结束但找不到 $JarPath" }
    Write-Ok 'jar 已就绪'
}

# ---------------- 基础设施 ----------------

# 分片表 = 6 张逻辑表 × 32 张 × 2 个库 = 384 张。少一张，订单/券的查询就会 500，
# 但后端进程本身照样能起、/api/health 也照样 200，所以必须显式检查。
function Get-ShardTableCount {
    $out = & docker exec ll-mysql mysql -uroot -proot123 -N -s -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema IN ('locallife_0','locallife_1')" 2>$null
    if ($LASTEXITCODE -ne 0) { return -1 }
    $line = @($out | Where-Object { $_ -match '^\d+$' } | Select-Object -First 1)
    if ($line.Count -eq 0) { return -1 }
    return [int]$line[0]
}

# schema-shards.sql 自带 CREATE DATABASE 和授权，整份重跑是幂等的（CREATE TABLE IF NOT EXISTS）。
function Ensure-Shards {
    $sql = Join-Path $RepoRoot 'db\sharding\schema-shards.sql'
    if (-not (Test-Path $sql)) { Fail "找不到 $sql：先跑 powershell -File scripts\gen-shard-ddl.ps1" }

    Write-Host '  检查分片表 ... ' -NoNewline
    $count = Get-ShardTableCount
    if ($count -eq 384) {
        Write-Host 'ok（384）' -ForegroundColor Green
        return
    }
    Write-Host ("缺（{0}/384），初始化 ..." -f $count) -ForegroundColor Yellow

    & docker cp $sql ll-mysql:/tmp/schema-shards.sql | Out-Null
    if ($LASTEXITCODE -ne 0) { Fail '把 schema-shards.sql 复制进容器失败' }
    & docker exec ll-mysql sh -c 'mysql --default-character-set=utf8mb4 -uroot -proot123 < /tmp/schema-shards.sql'
    if ($LASTEXITCODE -ne 0) { Fail '分片表初始化失败，看上面 mysql 的报错' }

    $count = Get-ShardTableCount
    if ($count -ne 384) { Fail ("初始化后分片表仍不完整：{0}/384" -f $count) }
    Write-Ok '分片表已初始化（384）'
}

function Start-Infra {
    Write-Step '启动基础设施（MySQL / Redis / RocketMQ）'
    if (-not (Test-Docker)) { Fail 'Docker 不可用：先启动 Docker Desktop 再重试' }

    # 开发库固定是容器里的 ll-mysql。3306 被外部 MySQL（例如本机原生服务被误启动）占用时，
    # 容器起不来，只能先用现成实例，但要明确提示，免得后端连到没有分片库的那一边。
    $externalMysql = $false
    $mysqlOwner = Get-PortOwner 3306
    if ($mysqlOwner -and $mysqlOwner.Name -notmatch 'docker') {
        $externalMysql = $true
        Write-Warn ("3306 被外部 MySQL {0} (pid {1}) 占用：开发库应为 ll-mysql，本次跳过容器 MySQL，后端连这个实例" -f $mysqlOwner.Name, $mysqlOwner.Pid)
        Write-Warn '不是故意的话，先停掉外部 MySQL 再重跑，让 ll-mysql 接管 3306'
    }

    Push-Location $RepoRoot
    if ($externalMysql) {
        & docker compose up -d redis rmqnamesrv rmqinit rmqbroker rmqdashboard
    } else {
        & docker compose up -d
    }
    $code = $LASTEXITCODE
    Pop-Location
    if ($code -ne 0) { Fail 'docker compose up 失败' }

    # 不用 --wait：rmqinit 是一次性容器，退出码 0 也会被当成失败。
    $waitList = @(
        [pscustomobject]@{ Name = 'll-redis'; Timeout = 60 }
        [pscustomobject]@{ Name = 'll-rmq-broker'; Timeout = 240 }
    )
    if (-not $externalMysql) {
        $waitList = @([pscustomobject]@{ Name = 'll-mysql'; Timeout = 180 }) + $waitList
    }

    foreach ($item in $waitList) {
        Write-Host ("  等 {0} healthy ... " -f $item.Name) -NoNewline
        if (Wait-ContainerHealthy $item.Name $item.Timeout) {
            Write-Host 'ok' -ForegroundColor Green
        } else {
            Write-Host '超时' -ForegroundColor Red
            Fail ("{0} 没在 {1}s 内变 healthy，看 docker compose logs {0}" -f $item.Name, $item.Timeout)
        }
    }

    if ($externalMysql) {
        # 外部实例不归脚本管：容器里没有它的 mysql 客户端，只能提示人工确认。
        Write-Warn '外部 MySQL 的分片表不由脚本检查；确认有 locallife_0/locallife_1，缺失时手工导入 db\sharding\schema-shards.sql'
    } else {
        Ensure-Shards
    }
}

# ---------------- 开窗口 ----------------

function Start-Window([string]$Label, [string]$Action) {
    $scriptPath = Join-Path $RepoRoot 'scripts\dev.ps1'
    $arg = '-NoExit -NoProfile -ExecutionPolicy Bypass -File "{0}" {1}' -f $scriptPath, $Action
    $proc = Start-Process -FilePath 'powershell.exe' -ArgumentList $arg -WorkingDirectory $RepoRoot -PassThru
    Write-Ok ("{0} 已在新窗口启动 (pid {1})" -f $Label, $proc.Id)
    return $proc.Id
}

# ---------------- 长驻进程（由窗口里的 _xxx 目标执行） ----------------

function Run-Backend {
    try { $Host.UI.RawUI.WindowTitle = 'LocalLife 后端 :8080' } catch { }
    Set-Location $RepoRoot
    & (Join-Path $RepoRoot 'run.ps1') -SkipBuild
}

function Run-Agent {
    try { $Host.UI.RawUI.WindowTitle = 'LocalLife Agent :8000' } catch { }
    Set-Location $RepoRoot
    & (Join-Path $RepoRoot 'agent\run.ps1')
}

function Run-Web {
    try { $Host.UI.RawUI.WindowTitle = 'LocalLife 前端 :5173' } catch { }
    $webDir = Join-Path $RepoRoot 'web'
    Set-Location $webDir

    $npm = Get-Command npm.cmd -ErrorAction SilentlyContinue
    if (-not $npm) { $npm = Get-Command npm -ErrorAction SilentlyContinue }
    if (-not $npm) { Fail '找不到 npm：把 Node.js 的目录加进 PATH' }

    if (-not (Test-Path (Join-Path $webDir 'node_modules'))) {
        Write-Step '首次运行，安装前端依赖'
        & $npm.Source install
        if ($LASTEXITCODE -ne 0) { Fail 'npm install 失败' }
    }

    & $npm.Source run dev
}

# ---------------- 汇总命令 ----------------

function Show-Urls {
    Write-Host ''
    Write-Host '  后端 Swagger  http://127.0.0.1:8080/swagger-ui.html' -ForegroundColor Green
    Write-Host '  后端健康     http://127.0.0.1:8080/api/health' -ForegroundColor Green
    Write-Host '  Agent 健康   http://127.0.0.1:8000/api/agent/health' -ForegroundColor Green
    Write-Host '  前端         http://127.0.0.1:5173' -ForegroundColor Green
    Write-Host '  RocketMQ     http://127.0.0.1:8180' -ForegroundColor Green
    Write-Host ''
    Write-Host '  停服务：make stop（容器保留）   make down（连容器一起停）' -ForegroundColor DarkGray
    Write-Host ''
}

# 开三个窗口 + 等健康检查 + 补记服务进程，up / start / run 共用。
function Start-WindowsAndWait($Pending) {
    Write-Step '开窗口'
    $started = @()
    foreach ($svc in $Pending) {
        $windowPid = Start-Window $svc.Label $svc.Action
        Add-Pid $svc.Name $windowPid
        $started += $svc
    }

    Write-Step '等健康检查'
    $failed = @()
    foreach ($svc in $started) {
        Write-Host ("  {0} :{1} ... " -f $svc.Label, $svc.Port) -NoNewline
        $healthy = Wait-Http $svc.Url $svc.Timeout
        # 后端进程起来≠能干活：再确认一次 db 是 UP。外部 MySQL 缺分片库时会卡在这里。
        if ($healthy -and $svc.Name -eq 'backend') {
            $healthy = Wait-BackendDb 60
        }
        if ($healthy) {
            Write-Host 'ok' -ForegroundColor Green
        } else {
            Write-Host '超时' -ForegroundColor Red
            $failed += $svc
        }
    }

    if ($failed.Count -gt 0) {
        $names = ($failed | ForEach-Object { $_.Label }) -join '、'
        if (@($failed | Where-Object { $_.Name -eq 'backend' }).Count -gt 0) {
            Write-Warn '后端进程在但 db 不是 UP：确认 3306 上就是开发库，且 locallife_0 / locallife_1 有 384 张分片表'
            Write-Warn '分片表缺失时：make db-shards（容器 MySQL）或手工导入 db\sharding\schema-shards.sql（外部 MySQL）'
        }
        Fail ("没起来：{0}。看对应的窗口，或跑 make status" -f $names)
    }

    # 窗口的包装进程有可能先退（比如从没有交互桌面的会话里启动），
    # 真正监听端口的是它的子进程，所以再按端口记一份，stop 时两级都收。
    foreach ($svc in $started) {
        $owner = Get-PortOwner $svc.Port
        if ($owner) { Add-Pid ("{0}-svc" -f $svc.Name) $owner.Pid }
    }
}

function Start-All([switch]$SkipBuild) {
    Start-Infra

    # 先看端口，再决定要不要构建：后端已经在跑的时候 jar 是锁着的，
    # 这时候去 mvn package 必失败，而且没必要。
    Write-Step '端口预检'
    $pending = @()
    foreach ($svc in $Services) {
        $owner = Get-PortOwner $svc.Port
        if ($owner) {
            Write-Warn ("{0} :{1} 已被 {2} (pid {3}) 占用，跳过" -f $svc.Label, $svc.Port, $owner.Name, $owner.Pid)
            continue
        }
        $pending += $svc
    }

    $needBackend = @($pending | Where-Object { $_.Name -eq 'backend' }).Count -gt 0
    if (-not $needBackend) {
        Write-Step '后端已在运行'
        Write-Ok '跳过构建，直接复用'
    } elseif ($SkipBuild) {
        Write-Step '跳过构建'
        if (-not (Test-Path $JarPath)) { Fail "找不到 $JarPath：先跑 make build，或去掉 up-fast" }
        Write-Ok '复用已有 jar'
    } else {
        Invoke-Build
    }

    if ($pending.Count -eq 0) {
        Write-Step '三个端口都已有人占着，没有需要启动的'
        Show-Urls
        return
    }

    Start-WindowsAndWait $pending
    Show-Urls
}

# 只起三个服务：不碰容器、不构建。
# -Force 时先把占用端口的进程强杀（自己的记录 + 别人起的都清），用于重启调试。
function Start-Only([switch]$Force) {
    if ($Force) {
        Write-Step '强制清端口'
        Stop-Tracked
        Stop-PortOwners
        Start-Sleep -Seconds 2
    }

    Write-Step '端口预检'
    $pending = @()
    foreach ($svc in $Services) {
        $owner = Get-PortOwner $svc.Port
        if ($owner) {
            Write-Warn ("{0} :{1} 已被 {2} (pid {3}) 占用，跳过" -f $svc.Label, $svc.Port, $owner.Name, $owner.Pid)
            continue
        }
        $pending += $svc
    }

    if ($pending.Count -eq 0) {
        Write-Step '三个端口都被占着，没有需要启动的'
        Show-Urls
        return
    }

    # start / run 不构建，所以 jar 必须已经存在
    $needBackend = @($pending | Where-Object { $_.Name -eq 'backend' }).Count -gt 0
    if ($needBackend -and -not (Test-Path $JarPath)) {
        Fail "找不到 $JarPath：先跑 make build，或直接 make（会连容器和构建一起做）"
    }

    Start-WindowsAndWait $pending
    Show-Urls
}

function Show-Status {
    Write-Step '端口'
    foreach ($svc in $Services) {
        $owner = Get-PortOwner $svc.Port
        if ($owner) {
            Write-Host ("  {0,-6} :{1}  pid {2}  {3}" -f $svc.Label, $svc.Port, $owner.Pid, $owner.Name)
        } else {
            Write-Host ("  {0,-6} :{1}  未启动" -f $svc.Label, $svc.Port) -ForegroundColor DarkGray
        }
    }

    Write-Step '容器'
    if (Test-Docker) {
        Push-Location $RepoRoot
        & docker compose ps
        Pop-Location
    } else {
        Write-Warn 'Docker 不可用（先启动 Docker Desktop）'
    }

    if (Test-JarLocked) {
        Write-Warn 'target jar 被运行中的后端占着，make build 会被拦下'
    }

    Write-Step '本脚本启动的进程'
    $list = @(Read-Pids)
    if ($list.Count -eq 0) {
        Write-Host '  无记录'
    } else {
        foreach ($item in $list) {
            if (-not $item) { continue }
            $alive = Get-Process -Id $item.Pid -ErrorAction SilentlyContinue
            $state = if ($alive) { '运行中' } else { '已退出' }
            Write-Host ("  {0,-12} pid {1,-7} {2}" -f $item.Name, $item.Pid, $state)
        }
    }
}

function Show-Logs {
    if (-not (Test-Docker)) { Fail 'Docker 不可用：先启动 Docker Desktop' }
    Push-Location $RepoRoot
    & docker compose logs -f --tail=100
    Pop-Location
}

function Stop-Tracked {
    # -svc 是真正监听端口的服务进程，排在前面先收；窗口包装进程后收
    $list = @(Read-Pids | Sort-Object { if ($_.Name -like '*-svc') { 0 } else { 1 } })
    if ($list.Count -eq 0) {
        Write-Warn '没有记录在案的进程（可能是 IDEA 里起的，或已经很干净）'
        return
    }
    foreach ($item in $list) {
        if (-not $item) { continue }
        $alive = Get-Process -Id $item.Pid -ErrorAction SilentlyContinue
        if (-not $alive) {
            Write-Warn ("{0} (pid {1}) 已不在" -f $item.Name, $item.Pid)
            continue
        }
        # /T 连子进程（java、uvicorn、vite）一起收
        & taskkill.exe /T /F /PID $item.Pid | Out-Null
        Write-Ok ("已停止 {0} (pid {1})" -f $item.Name, $item.Pid)
    }
    Remove-Item $PidFile -Force -ErrorAction SilentlyContinue
}

# 强杀仍然占着 8080/8000/5173 的进程（可能是 IDEA 里起的，或上次没记上的）。
# 只针对监听端口的那个进程，不按进程名扫，避免误杀。
function Stop-PortOwners {
    foreach ($svc in $Services) {
        $owner = Get-PortOwner $svc.Port
        if (-not $owner) { continue }
        & taskkill.exe /F /PID $owner.Pid | Out-Null
        if ($LASTEXITCODE -eq 0) {
            Write-Ok ("已结束 {0} :{1} 上的 pid {2} ({3})" -f $svc.Label, $svc.Port, $owner.Pid, $owner.Name)
        } else {
            Write-Warn ("结束 {0} :{1} 上的 pid {2} 失败，可能需要管理员权限" -f $svc.Label, $svc.Port, $owner.Pid)
        }
    }
}

function Invoke-ComposeDown {
    if (-not (Test-Docker)) {
        Write-Warn 'Docker 不可用，跳过 docker compose down'
        return
    }
    Write-Step '停容器'
    Push-Location $RepoRoot
    & docker compose down
    Pop-Location
}

function Invoke-CleanData {
    $answer = Read-Host '这会删除 MySQL / Redis / RocketMQ 的全部数据卷，输入 yes 继续'
    if ($answer -ne 'yes') {
        Write-Host '已取消'
        return
    }
    Stop-Tracked
    if (-not (Test-Docker)) { Fail 'Docker 不可用：先启动 Docker Desktop' }
    Push-Location $RepoRoot
    & docker compose down -v
    Pop-Location
}

function Invoke-Sql([string]$File) {
    if (-not (Test-Docker)) { Fail 'Docker 不可用：先启动 Docker Desktop' }
    Write-Step "执行 db/init/$File"
    $remote = "/docker-entrypoint-initdb.d/$File"
    & docker exec ll-mysql sh -c "mysql -uroot -proot123 locallife < $remote"
    if ($LASTEXITCODE -ne 0) { Fail "$File 执行失败" }
    Write-Ok '完成'
}

function Show-Help {
    Write-Host ''
    Write-Host 'LocalLife 本地开发入口' -ForegroundColor Cyan
    Write-Host ''
    Write-Host '  make              一键启动：容器 + 后端 :8080 + Agent :8000 + 前端 :5173'
    Write-Host '  make up-fast      同上，但跳过 mvn 构建，复用已有 jar'
    Write-Host '  make start        只起三个服务（容器就绪时用，不构建；端口占用就跳过）'
    Write-Host '  make run          强杀占用 8080/8000/5173 的进程，再起三个服务'
    Write-Host '  make infra        只起 MySQL / Redis / RocketMQ 并等健康'
    Write-Host '  make build        只构建后端 jar（自动找 JDK 21）'
    Write-Host '  make backend      只跑后端（前台，:8080）'
    Write-Host '  make agent        只跑 Agent（前台，:8000）'
    Write-Host '  make web          只跑前端（前台，:5173）'
    Write-Host '  make status       端口 / 容器 / 本脚本启动的进程'
    Write-Host '  make logs         跟随容器日志'
    Write-Host '  make stop         停三个服务进程，容器保留'
    Write-Host '  make down         stop + docker compose down（数据卷保留）'
    Write-Host '  make clean        down -v，清空全部数据（要输 yes）'
    Write-Host '  make db-schema    重建缺失的表（幂等）'
    Write-Host '  make db-seed      重新灌种子数据（非幂等）'
    Write-Host '  make db-shards    补分片库/384 张分片表（幂等，只对容器 MySQL）'
    Write-Host '  make help         本页'
    Write-Host ''
    Write-Host '  也可以直接调脚本：.\scripts\dev.ps1 <目标>'
    Write-Host ''
}

# ---------------- 入口 ----------------

switch ($Command.ToLower()) {
    'up' { Start-All }
    'up-fast' { Start-All -SkipBuild }
    'start' { Start-Only }
    'run' { Start-Only -Force }
    'infra' { Start-Infra }
    'build' { Invoke-Build }
    'backend' { Run-Backend }
    'agent' { Run-Agent }
    'web' { Run-Web }
    'status' { Show-Status }
    'logs' { Show-Logs }
    'stop' { Stop-Tracked }
    'down' { Stop-Tracked; Invoke-ComposeDown }
    'clean' { Invoke-CleanData }
    'db-schema' { Invoke-Sql 'schema.sql' }
    'db-seed' { Invoke-Sql 'seed.sql' }
    'db-shards' {
        if (-not (Test-Docker)) { Fail 'Docker 不可用：先启动 Docker Desktop 再重试' }
        if (-not (Wait-ContainerHealthy 'll-mysql' 15)) { Fail 'll-mysql 没在跑：先 make infra（3306 被外部 MySQL 占用时，脚本不会起容器 MySQL，请手工导入 schema-shards.sql）' }
        Ensure-Shards
    }
    '_backend' { Run-Backend }
    '_agent' { Run-Agent }
    '_web' { Run-Web }
    'help' { Show-Help }
    default { Show-Help }
}
