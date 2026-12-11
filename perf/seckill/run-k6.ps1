param(
    [ValidateSet('rate', 'burst')]
    [string]$Mode = 'rate',
    [string]$Base = 'http://127.0.0.1:8080',
    [long]$Tid = 990001,
    [int]$Rps = 1000,
    [int]$Duration = 10,
    [int]$Vus = 1000,
    [int]$Offset = 0,
    [int]$PreVus = 1000,
    [int]$MaxVus = 6000,
    [string]$Tokens = 'target/perf/tokens.jsonl',
    [string]$K6 = 'k6'
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$tokensPath = (Resolve-Path (Join-Path $root $Tokens)).Path
$script = if ($Mode -eq 'burst') {
    Join-Path $PSScriptRoot 'k6/burst-ramp.js'
} else {
    Join-Path $PSScriptRoot 'k6/rate.js'
}
$outDir = Join-Path $root 'target/perf'
New-Item -ItemType Directory -Force $outDir | Out-Null
$run = Get-Date -Format 'MMddHHmmss'
$summary = Join-Path $outDir "summary-$run.json"

$k6Args = @(
    'run', '--quiet',
    '--summary-export', $summary,
    '-e', "BASE=$Base",
    '-e', "TID=$Tid",
    '-e', "TOKENS=$($tokensPath.Replace('\', '/'))",
    '-e', "RUN=$run",
    '-e', "RPS=$Rps",
    '-e', "DURATION=$Duration",
    '-e', "VUS=$Vus",
    '-e', "OFFSET=$Offset",
    '-e', "PRE_VUS=$PreVus",
    '-e', "MAX_VUS=$MaxVus",
    $script
)

& $K6 @k6Args
if ($LASTEXITCODE -ne 0) {
    throw "k6 failed with exit code $LASTEXITCODE"
}
Write-Host "summary=$summary"
