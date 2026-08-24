[CmdletBinding()]
param(
    [string]$Serial = "emulator-5554",
    [string]$Package = "com.thomrnowtea.livetracks.debug",
    [string]$TestClass = "com.thomrnowtea.livetracks.LiveTracksSmokeTest",
    [string]$Runner = "com.thomrnowtea.livetracks.debug.test/androidx.test.runner.AndroidJUnitRunner"
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

function Resolve-Adb {
    $command = Get-Command adb -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }

    $sdkRoot = @($env:ANDROID_SDK_ROOT, $env:ANDROID_HOME) |
        Where-Object { -not [string]::IsNullOrWhiteSpace($_) } |
        Select-Object -First 1
    if ($sdkRoot) {
        $candidate = Join-Path $sdkRoot "platform-tools/adb.exe"
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }

    $localSdkAdb = Join-Path $env:LOCALAPPDATA "Android/Sdk/platform-tools/adb.exe"
    if (Test-Path -LiteralPath $localSdkAdb) { return $localSdkAdb }
    throw "adb was not found. Add Android SDK platform-tools to PATH or set ANDROID_SDK_ROOT."
}

function Invoke-Adb {
    param([Parameter(Mandatory)] [string[]]$Arguments)

    $output = & $script:Adb -s $Serial @Arguments 2>&1
    $exitCode = $LASTEXITCODE
    $text = ($output | ForEach-Object { $_.ToString() }) -join "`n"
    if ($exitCode -ne 0) {
        throw "adb $($Arguments -join ' ') failed ($exitCode): $text"
    }
    return $text.Trim()
}

$repoRoot = Split-Path $PSScriptRoot -Parent
$gradle = Join-Path $repoRoot "gradlew.bat"
$appApk = Join-Path $repoRoot "app/build/outputs/apk/debug/app-debug.apk"
$testApk = Join-Path $repoRoot "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
$script:Adb = Resolve-Adb

if (-not $env:JAVA_HOME) {
    $androidStudioJdk = "C:\Program Files\Android\Android Studio\jbr"
    if (Test-Path -LiteralPath $androidStudioJdk) { $env:JAVA_HOME = $androidStudioJdk }
}

Push-Location $repoRoot
try {
    & $gradle :app:assembleDebug :app:assembleDebugAndroidTest
    if ($LASTEXITCODE -ne 0) { throw "Android test APK build failed." }
} finally {
    Pop-Location
}

if (-not (Test-Path -LiteralPath $appApk)) { throw "App APK was not produced: $appApk" }
if (-not (Test-Path -LiteralPath $testApk)) { throw "Test APK was not produced: $testApk" }
if ((Invoke-Adb -Arguments @("get-state")) -ne "device") { throw "Device '$Serial' is not ready." }

$installed = Invoke-Adb -Arguments @("shell", "pm", "path", $Package)
if ([string]::IsNullOrWhiteSpace($installed)) {
    Write-Warning "$Package is not installed; this run has no pre-existing app data to preserve."
}

# `install -r` updates in place. Do not replace this with Gradle connected* tasks:
# Android Gradle Plugin uninstalls the target package after those tasks and wipes its data.
Invoke-Adb -Arguments @("install", "-r", "-t", $appApk) | Write-Host
Invoke-Adb -Arguments @("install", "-r", "-t", $testApk) | Write-Host

$result = Invoke-Adb -Arguments @(
    "shell", "am", "instrument", "-w", "-r",
    "-e", "class", $TestClass,
    $Runner
)
$result | Write-Host

if ($result -match "FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_STATUS_CODE: -2|shortMsg=Process crashed") {
    throw "Instrumented smoke suite failed."
}
if ($result -notmatch "(?m)^OK \(\d+ tests?\)$") {
    throw "Instrumented smoke suite did not report a successful JUnit completion."
}

Write-Host "LiveTracks instrumented smoke suite passed without uninstalling $Package." -ForegroundColor Green
