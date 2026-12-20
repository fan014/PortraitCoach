param(
    [ValidateRange(1, 65535)]
    [int]$Port = 8000,
    [string]$Python = 'python'
)

$ErrorActionPreference = 'Stop'

function New-RandomSecret {
    $bytes = [byte[]]::new(32)
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $rng.GetBytes($bytes)
        return [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
    } finally {
        $rng.Dispose()
    }
}

$apiKey = $env:PORTRAITCOACH_PEXELS_KEY
if (-not $apiKey) { $apiKey = $env:PEXELS_API_KEY }
if (-not $apiKey) {
    throw "Missing Pexels API Key. Set `$env:PORTRAITCOACH_PEXELS_KEY before running this script."
}

$repoRoot = Split-Path -Parent $PSScriptRoot
$serviceDir = Join-Path $repoRoot 'services/api'
$workerDir = Join-Path $repoRoot 'services/worker'
$pilotKey = New-RandomSecret
$pythonPathParts = @($workerDir, $serviceDir)
if ($env:PYTHONPATH) { $pythonPathParts += $env:PYTHONPATH }

$settings = @{
    PORTRAITCOACH_DEMO = '0'
    PORTRAITCOACH_PILOT_KEYS = (@{ pilot = $pilotKey } | ConvertTo-Json -Compress)
    PORTRAITCOACH_SIGNING_KEY = (New-RandomSecret)
    PORTRAITCOACH_PUBLIC_BASE_URL = "http://127.0.0.1:$Port"
    PORTRAITCOACH_DATABASE_URL = 'sqlite:///.data/pexels.sqlite3'
    PORTRAITCOACH_MEDIA_DIR = '.data/pexels-media'
    PORTRAITCOACH_INLINE_WORKER = '1'
    PORTRAITCOACH_SEARCH_BACKEND = 'portraitcoach_worker.pexels_backend:create_backend'
    PORTRAITCOACH_SOURCE_PEXELS = '1'
    PORTRAITCOACH_FETCH_MEDIA = '1'
    PORTRAITCOACH_PEXELS_KEY = $apiKey
    PYTHONPATH = ($pythonPathParts | Where-Object { $_ }) -join ';'
}
$previous = @{}

Push-Location -LiteralPath $serviceDir
try {
    New-Item -ItemType Directory -Path '.data' -Force | Out-Null
    foreach ($name in $settings.Keys) {
        $previous[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
        [Environment]::SetEnvironmentVariable($name, $settings[$name], 'Process')
    }
    Write-Host "Pexels portrait API: $($settings.PORTRAITCOACH_PUBLIC_BASE_URL)/docs"
    Write-Host "Pilot credential (local only): $pilotKey"
    Write-Host "Pexels is an international source; verify reachability from the team network."
    & $Python -m uvicorn portraitcoach_api.app:create_app --factory --host 127.0.0.1 --port $Port --no-access-log
    if ($LASTEXITCODE -ne 0) { throw "Business API failed to start, exit code $LASTEXITCODE" }
} finally {
    foreach ($name in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($name, $previous[$name], 'Process')
    }
    Pop-Location
}
