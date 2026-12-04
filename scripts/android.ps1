param(
    [string]$ToolchainRoot = 'D:\android-toolchain',
    [string[]]$Tasks = @('assembleDebug', 'testDebugUnitTest', 'lintDebug')
)
$ErrorActionPreference = 'Stop'
$env:JAVA_HOME = Join-Path $ToolchainRoot 'jdk-17'
$env:ANDROID_HOME = Join-Path $ToolchainRoot 'sdk'
$env:ANDROID_USER_HOME = Join-Path $env:USERPROFILE '.android'
$env:GRADLE_USER_HOME = Join-Path $env:USERPROFILE '.gradle'
$gradleExecutable = Join-Path $ToolchainRoot 'gradle-8.11.1\bin\gradle.bat'
foreach ($required in @($gradleExecutable, "$env:JAVA_HOME\bin\java.exe", "$env:ANDROID_HOME\platforms\android-35\android.jar")) {
    if (!(Test-Path -LiteralPath $required)) { throw "Missing toolchain file: $required" }
}
$androidProject = Join-Path $PSScriptRoot '..\apps\android'
& $gradleExecutable -p $androidProject --console=plain @Tasks
exit $LASTEXITCODE
