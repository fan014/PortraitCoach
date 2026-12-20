param(
    [string]$ToolchainRoot = '',
    [string[]]$Tasks = @('assembleDebug', 'testDebugUnitTest', 'lintDebug')
)
$ErrorActionPreference = 'Stop'
if (-not $ToolchainRoot) {
    $localToolchain = Join-Path $PSScriptRoot '..\.local-toolchain'
    $ToolchainRoot = if (Test-Path -LiteralPath (Join-Path $localToolchain 'gradle-8.11.1\bin\gradle.bat')) {
        (Resolve-Path -LiteralPath $localToolchain).Path
    } else {
        'D:\android-toolchain'
    }
}
$bundledJdk = Join-Path $ToolchainRoot 'jdk-17'
if (Test-Path -LiteralPath (Join-Path $bundledJdk 'bin\java.exe')) {
    $env:JAVA_HOME = $bundledJdk
} elseif (-not $env:JAVA_HOME -or -not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    throw "Missing JDK 17+; set JAVA_HOME or place jdk-17 under $ToolchainRoot"
}
$sdkCandidates = @((Join-Path $ToolchainRoot 'sdk'), (Join-Path $ToolchainRoot 'android-sdk'))
$sdkRoot = $sdkCandidates | Where-Object { Test-Path -LiteralPath (Join-Path $_ 'platforms\android-35\android.jar') } | Select-Object -First 1
if (-not $sdkRoot) { throw "Missing Android SDK 35 under $ToolchainRoot (sdk or android-sdk)" }
$env:ANDROID_HOME = $sdkRoot
$env:ANDROID_USER_HOME = Join-Path $env:USERPROFILE '.android'
$env:GRADLE_USER_HOME = Join-Path $env:USERPROFILE '.gradle'
$gradleExecutable = Join-Path $ToolchainRoot 'gradle-8.11.1\bin\gradle.bat'
foreach ($required in @($gradleExecutable, "$env:JAVA_HOME\bin\java.exe", "$env:ANDROID_HOME\platforms\android-35\android.jar")) {
    if (!(Test-Path -LiteralPath $required)) { throw "Missing toolchain file: $required" }
}
$androidProject = Join-Path $PSScriptRoot '..\apps\android'
& $gradleExecutable -p $androidProject --console=plain @Tasks
exit $LASTEXITCODE
