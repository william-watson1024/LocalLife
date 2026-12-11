# Restart the LocalLife backend with a chosen coupon-task engine (v1 / v2).
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File perf/coupon-task/restart-server.ps1 -Engine v1 -V1MaxUsers 10000
#   powershell -NoProfile -ExecutionPolicy Bypass -File perf/coupon-task/restart-server.ps1 -Engine v2
param(
    [ValidateSet('v1', 'v2')][string]$Engine = 'v2',
    [int]$V1MaxUsers = 1000,
    [string]$Jar = 'target\locallife-server-0.1.0.jar',
    [string]$LogDir = 'target\perf\coupon-task',
    [int]$HealthTimeoutSeconds = 150
)
$ErrorActionPreference = 'Stop'

$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$jarPath = Join-Path $root $Jar
if (-not (Test-Path $jarPath)) {
    throw "jar not found: $jarPath (run .\run.ps1 or 'mvn -B -DskipTests package' first)"
}

function Get-JdkMajor([string]$jdkHome) {
    $release = Join-Path $jdkHome 'release'
    if (-not (Test-Path $release)) { return 0 }
    $line = Get-Content $release | Where-Object { $_ -match '^JAVA_VERSION="(\d+)' } |
        Select-Object -First 1
    if (-not $line) { return 0 }
    return [int]([regex]::Match($line, '^JAVA_VERSION="(\d+)').Groups[1].Value)
}

function Resolve-Java {
    $homes = @()
    if ($env:JAVA_HOME) { $homes += $env:JAVA_HOME }
    $jdks = Join-Path $env:USERPROFILE '.jdks'
    if (Test-Path $jdks) {
        $homes += Get-ChildItem $jdks -Directory | Sort-Object Name -Descending |
            ForEach-Object { $_.FullName }
    }
    foreach ($h in $homes) {
        $exe = Join-Path $h 'bin\java.exe'
        if ((Test-Path $exe) -and ((Get-JdkMajor $h) -eq 21)) { return $exe }
    }
    $onPath = Get-Command java.exe -ErrorAction SilentlyContinue
    if ($onPath) { return $onPath.Source }
    throw 'JDK 21 not found: set JAVA_HOME to a JDK 21 or put one under ~/.jdks'
}

$java = Resolve-Java
$logPath = Join-Path $root $LogDir
New-Item -ItemType Directory -Force $logPath | Out-Null

$listeners = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue
foreach ($l in $listeners) {
    Write-Host "stopping pid $($l.OwningProcess)"
    Stop-Process -Id $l.OwningProcess -Force -ErrorAction SilentlyContinue
}
for ($i = 0; $i -lt 40; $i++) {
    if (-not (Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue)) { break }
    Start-Sleep -Milliseconds 500
}

$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$out = Join-Path $logPath "server-$Engine-$stamp.log"
$err = Join-Path $logPath "server-$Engine-$stamp.err.log"
$javaArgs = @(
    '-Dstdout.encoding=UTF-8',
    '-Dstderr.encoding=UTF-8',
    '-jar', $jarPath,
    "--coupon.task.engine=$Engine"
)
if ($Engine -eq 'v1') { $javaArgs += "--coupon.task.v1-max-users=$V1MaxUsers" }

$sw = [System.Diagnostics.Stopwatch]::StartNew()
$p = Start-Process -FilePath $java -ArgumentList $javaArgs -WorkingDirectory $root `
    -RedirectStandardOutput $out -RedirectStandardError $err -WindowStyle Hidden -PassThru
Write-Host "started pid=$($p.Id) engine=$Engine log=$out"

$deadline = (Get-Date).AddSeconds($HealthTimeoutSeconds)
$ok = $false
while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 2
    try {
        $h = Invoke-RestMethod -Uri 'http://127.0.0.1:8080/api/health' -TimeoutSec 3
        if ($h.code -eq 0) { $ok = $true; break }
    } catch { }
}
if (-not $ok) { throw "server did not become healthy; see $out / $err" }
$sw.Stop()
Write-Host "healthy after $([Math]::Round($sw.Elapsed.TotalSeconds, 1))s"
[pscustomobject]@{ pid = $p.Id; engine = $Engine; log = $out; err = $err } | ConvertTo-Json
