# 启动本地开发服务（自动定位 JDK 21）
# 用法： .\run.ps1            构建并启动
#        .\run.ps1 -SkipBuild 跳过构建
#
# 四个 PowerShell 5.1 的坑，全踩过一遍，写在这里省得再踩：
# 1) 本文件必须保持 UTF-8 with BOM。无 BOM 的 UTF-8 会被当成 GBK 读，
#    中文注释会干扰语法解析，报出莫名其妙的 "缺少 }" 错误。
# 2) 不能设 $ErrorActionPreference = 'Stop'。java 把版本和日志写到 stderr，
#    在 Stop 模式下 `2>&1` 收到 stderr 会抛 NativeCommandError 直接中断脚本。
# 3) 变量名不能叫 $home —— 它是 PowerShell 的只读自动变量。
# 4) 判断 JDK 版本不要靠 `java -version`：那玩意走 stderr，PowerShell 会把它当
#    错误记录，开了 SilentlyContinue 又连内容一起吞掉。改为读 JDK 目录下的
#    release 文件，纯文本，零副作用。

param(
    [switch]$SkipBuild
)

# ---- 读 release 文件拿版本，比 java -version 干净得多 --------------------
function Get-JdkMajorVersion {
    param([string]$JdkPath)
    $release = Join-Path $JdkPath 'release'
    if (-not (Test-Path $release)) { return $null }
    $line = Get-Content $release | Where-Object { $_ -match '^JAVA_VERSION="(\d+)' } | Select-Object -First 1
    if (-not $line) { return $null }
    [int]([regex]::Match($line, '^JAVA_VERSION="(\d+)').Groups[1].Value)
}

# ---- 自动寻找 JDK 21 ----------------------------------------------------
# 顺序：JAVA_HOME → IDEA 托管目录 ~\.jdks
# 本机默认 JAVA_HOME 指向 JDK 8，所以不能直接用，必须校验版本。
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
        if ((Get-JdkMajorVersion -JdkPath $jdk) -eq 21) { return $jdk }
    }
    return $null
}

$JdkHome = Resolve-Jdk21

if (-not $JdkHome) {
    Write-Host '找不到 JDK 21。请在 JAVA_HOME 或 ~\.jdks 下放一个 JDK 21。' -ForegroundColor Red
    exit 1
}

$env:JAVA_HOME = $JdkHome
$env:PATH = "$JdkHome\bin;$env:PATH"

Write-Host "JAVA_HOME = $env:JAVA_HOME" -ForegroundColor Cyan
Write-Host "JDK major  = 21"

# ---- 构建 ---------------------------------------------------------------
$jar = 'target\locallife-server-0.1.0.jar'

if (-not $SkipBuild) {
    Write-Host "`n=== 构建 ===" -ForegroundColor Cyan
    mvn -B -DskipTests clean package
    if ($LASTEXITCODE -ne 0) {
        Write-Host '构建失败' -ForegroundColor Red
        exit $LASTEXITCODE
    }
}

if (-not (Test-Path $jar)) {
    Write-Host "找不到 $jar，请先去掉 -SkipBuild 构建一次" -ForegroundColor Red
    exit 1
}

# ---- 秒杀 topic ----------------------------------------------------------
# 消费端按物理片顺序发送，topic 必须是 64 队列；不建的话功能正常但批量消费退化。
# 脚本幂等，broker 没起时只打印跳过，不阻塞其它模块启动。
$ensureTopic = Join-Path $PSScriptRoot 'scripts\ensure-seckill-topic.ps1'
if (Test-Path $ensureTopic) {
    Write-Host "`n=== 秒杀 topic ===" -ForegroundColor Cyan
    # 用独立进程 + Bypass 调用：本机执行策略会拦未签名脚本，直接 & 调用会报 UnauthorizedAccess
    powershell -NoProfile -ExecutionPolicy Bypass -File $ensureTopic
}

# ---- 启动 ---------------------------------------------------------------
Write-Host "`n=== 启动 ===" -ForegroundColor Cyan
Write-Host 'Swagger: http://127.0.0.1:8080/swagger-ui.html' -ForegroundColor Green
Write-Host 'Health : http://127.0.0.1:8080/api/health' -ForegroundColor Green

# 中文日志按 UTF-8 输出；Windows 控制台默认是 936(GBK)，不切码页会把 UTF-8
# 当成 GBK 解码，日志就显示成「[搴撳瓨]」这种乱码。切码页放在构建之后，
# 避免影响 mvn / Write-Host 的中文输出。
chcp 65001 | Out-Null
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
& "$JdkHome\bin\java.exe" "-Dstdout.encoding=UTF-8" "-Dstderr.encoding=UTF-8" -jar $jar
