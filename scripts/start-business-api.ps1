param(
    [ValidateRange(1, 65535)]
    [int]$Port = 8000,
    [string]$Python = 'python'
)

$ErrorActionPreference = 'Stop'

function New-DemoSecret {
    $bytes = [byte[]]::new(32)
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $rng.GetBytes($bytes)
        return [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
    } finally {
        $rng.Dispose()
    }
}

$serviceDir = Join-Path (Split-Path -Parent $PSScriptRoot) 'services/api'
$pilotKey = New-DemoSecret
$demoSettings = @{
    PORTRAITCOACH_DEMO = '1'
    PORTRAITCOACH_PILOT_KEYS = (@{ demo = $pilotKey } | ConvertTo-Json -Compress)
    PORTRAITCOACH_SIGNING_KEY = (New-DemoSecret)
    PORTRAITCOACH_PUBLIC_BASE_URL = "http://127.0.0.1:$Port"
    PORTRAITCOACH_DATABASE_URL = 'sqlite:///.data/demo.sqlite3'
    PORTRAITCOACH_MEDIA_DIR = '.data/demo-media'
    PORTRAITCOACH_INLINE_WORKER = '1'
    PORTRAITCOACH_SEARCH_BACKEND = ''
}
$previous = @{}

Push-Location -LiteralPath $serviceDir
try {
    New-Item -ItemType Directory -Path '.data' -Force | Out-Null
    foreach ($name in $demoSettings.Keys) {
        $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
        [Environment]::SetEnvironmentVariable($name, $demoSettings[$name], 'Process')
    }
    Write-Host "本地模拟 API：$($demoSettings.PORTRAITCOACH_PUBLIC_BASE_URL)/docs"
    Write-Host "本次内测凭据（仅本机模拟）：$pilotKey"
    & $Python -m uvicorn portraitcoach_api.app:create_app --factory --host 127.0.0.1 --port $Port --no-access-log
    if ($LASTEXITCODE -ne 0) { throw "业务 API 启动失败，退出码 $LASTEXITCODE" }
} finally {
    foreach ($name in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process')
    }
    Pop-Location
}
