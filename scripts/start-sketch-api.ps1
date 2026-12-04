param(
    [string]$ModelName = 'doubao-seedream-5-0-flash-260915',
    [string]$PythonPath = (Join-Path $env:USERPROFILE '.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe')
)
$ErrorActionPreference = 'Stop'
if (!(Test-Path -LiteralPath $PythonPath)) { throw 'Pass -PythonPath with your Python 3.11+ executable; install services/sketch-api/requirements.txt first.' }
$apiSecret = Read-Host 'Volcengine Ark API Key (hidden; not saved)' -AsSecureString
$gatewaySecret = Read-Host 'Choose a gateway token; enter the same token in the app (hidden)' -AsSecureString
$apiPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($apiSecret)
$gatewayPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($gatewaySecret)
try {
    $env:ARK_API_KEY = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($apiPointer)
    $env:SKETCH_APP_TOKEN = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($gatewayPointer)
    $env:SEEDREAM_MODEL = $ModelName
    $env:SEEDREAM_API_URL = 'https://ark.cn-beijing.volces.com/api/v3/images/generations'
    $env:SKETCH_HOST = '127.0.0.1'
    Write-Host 'Gateway listening at http://127.0.0.1:8787/v1/sketch. For USB testing run adb reverse tcp:8787 tcp:8787 in another terminal.'
    & $PythonPath (Join-Path $PSScriptRoot '../services/sketch-api/server.py')
} finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($apiPointer)
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($gatewayPointer)
    Remove-Item Env:ARK_API_KEY,Env:SKETCH_APP_TOKEN -ErrorAction SilentlyContinue
}
