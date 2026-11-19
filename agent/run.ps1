param(
    [switch]$Reload
)

# Do not use Stop: pip/uv/uvicorn write normal progress to stderr, and PowerShell
# turns that into NativeCommandError. Exit codes are checked explicitly below.
$ErrorActionPreference = 'Continue'
Set-Location $PSScriptRoot

$python = Get-Command python -ErrorAction SilentlyContinue
if (-not $python) {
    Write-Host 'Python not found. Install Python 3.11+ and retry.' -ForegroundColor Red
    exit 1
}

if (-not (Test-Path '.venv\Scripts\python.exe')) {
    Write-Host '=== create venv ===' -ForegroundColor Cyan
    & $python.Source -m venv .venv
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}

Write-Host '=== install requirements ===' -ForegroundColor Cyan
$indexUrl = if ($env:PIP_INDEX_URL) { $env:PIP_INDEX_URL } else { 'https://pypi.org/simple' }
$uv = Get-Command uv -ErrorAction SilentlyContinue
if ($uv) {
    & $uv.Source pip install --python .\.venv\Scripts\python.exe --index-url $indexUrl -r requirements.txt
} else {
    & .\.venv\Scripts\python.exe -m pip install --disable-pip-version-check --only-binary=:all: --index-url $indexUrl -q -r requirements.txt
}
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$uvicornArgs = @('-m', 'uvicorn', 'app.main:app', '--host', '127.0.0.1', '--port', '8000')
if ($Reload) { $uvicornArgs += '--reload' }

Write-Host 'Agent : http://127.0.0.1:8000/api/agent/health' -ForegroundColor Green
Write-Host 'Config: edit agent\.env, then restart' -ForegroundColor Green
& .\.venv\Scripts\python.exe @uvicornArgs
