# Verifies the project end to end and writes APKs to dist/.
#
#   powershell -File scripts/verify.ps1
#
# Exits non-zero if any check fails.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$Root = Split-Path -Parent $PSScriptRoot

# Toolchain locations: use whatever the caller already exported, and only fall
# back to this machine's layout so the script also works with no setup at all.
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-17.0.20.1-hotspot' }
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = 'F:\Tools\android-sdk' }
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
if (-not $env:GRADLE_USER_HOME) {
    $env:GRADLE_USER_HOME = 'F:\Tools\gradle-home'
    $env:TMP = Join-Path $env:GRADLE_USER_HOME 'tmp'
    $env:TEMP = $env:TMP
}

# Prefer the wrapper committed with the repo, then a local Gradle install.
$wrapper = Join-Path $Root 'gradlew.bat'
$gradle = if (Test-Path $wrapper) { $wrapper } else { 'F:\Tools\gradle-8.11.1\bin\gradle.bat' }
$failures = @()

# Read once from the build script so the dist/ filenames cannot drift from the
# version the APK actually reports.
$Version = ([regex]::Match(
    (Get-Content (Join-Path $Root 'app\build.gradle.kts') -Raw),
    'versionName\s*=\s*"([^"]+)"'
)).Groups[1].Value
if (-not $Version) { throw 'could not read versionName from app/build.gradle.kts' }
Write-Host "version $Version" -ForegroundColor DarkGray

function Step($name) { Write-Host "`n=== $name ===" -ForegroundColor Cyan }
function Fail($msg) { Write-Host "  FAIL $msg" -ForegroundColor Red; $script:failures += $msg }
function Pass($msg) { Write-Host "  ok   $msg" -ForegroundColor Green }

Push-Location $Root
try {
    Step 'Build + JVM unit tests'
    & $gradle --no-daemon testDebugUnitTest assembleDebug assembleRelease 2>&1 |
        Where-Object { $_ -match '^e:|FAILED|BUILD' } | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { Fail 'gradle build failed' }

    $unitTests = 0; $unitFails = 0
    Get-ChildItem 'app\build\test-results\testDebugUnitTest\*.xml' -ErrorAction SilentlyContinue | ForEach-Object {
        $x = ([xml](Get-Content $_.FullName)).testsuite
        $unitTests += [int]$x.tests; $unitFails += [int]$x.failures
    }
    if ($unitFails -eq 0 -and $unitTests -gt 0) { Pass "$unitTests unit tests" }
    else { Fail "$unitTests unit tests with $unitFails failures" }

    Step 'Independent GIF validation (Pillow)'
    $fixtures = 'app\build\gif-fixtures'
    if (Test-Path $fixtures) {
        $out = & python 'scripts\verify_gif.py' $fixtures 2>&1
        $out | Select-Object -Last 2 | ForEach-Object { Write-Host "  $_" }
        if ($LASTEXITCODE -eq 0) { Pass 'GIFs decode correctly in a third-party decoder' }
        else { Fail 'GIF validation failed' }
    } else {
        Fail 'no gif fixtures were produced'
    }

    Step 'Signed release APK'
    $apk = 'app\build\outputs\apk\release\app-release.apk'
    if (-not (Test-Path $apk)) { Fail 'release APK missing' }
    else {
        $sig = & "$env:ANDROID_HOME\build-tools\35.0.0\apksigner.bat" verify --print-certs $apk 2>&1
        if ($sig -match 'Signer #1 certificate DN') {
            Pass 'APK signature verified'
            ($sig | Select-Object -First 1).Trim() | ForEach-Object { Write-Host "  $_" }
        } else { Fail 'APK is not signed' }

        New-Item -ItemType Directory -Force -Path 'dist' | Out-Null
        # Only the version just built stays in dist/: stale APKs get confused for
        # current ones when picking a file to install.
        Get-ChildItem 'dist\*.apk' |
            Where-Object { $_.Name -notlike "XGifDownloader-$Version-*.apk" } |
            ForEach-Object {
                Remove-Item $_.FullName -Force
                Write-Host "  removed stale $($_.Name)" -ForegroundColor DarkGray
            }
        Copy-Item $apk "dist\XGifDownloader-$Version-release.apk" -Force
        Copy-Item 'app\build\outputs\apk\debug\app-debug.apk' "dist\XGifDownloader-$Version-debug.apk" -Force
        Get-ChildItem 'dist\*.apk' | ForEach-Object {
            Pass ("{0}  {1:N1} MB" -f $_.Name, ($_.Length / 1MB))
        }
    }

    Step 'Device tests (skipped when no device is attached)'
    $adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
    $devices = (& $adb devices) | Where-Object { $_ -match '\sdevice$' }
    if ($devices) {
        & $gradle --no-daemon connectedDebugAndroidTest 2>&1 |
            Where-Object { $_ -match 'FAILED|BUILD|tests on' } | ForEach-Object { Write-Host $_ }
        $dt = 0; $df = 0
        Get-ChildItem 'app\build\outputs\androidTest-results\connected\debug\*.xml' -ErrorAction SilentlyContinue | ForEach-Object {
            $x = ([xml](Get-Content $_.FullName)).testsuite
            $dt += [int]$x.tests; $df += [int]$x.failures
        }
        if ($df -eq 0 -and $dt -gt 0) { Pass "$dt device tests" }
        else { Fail "$dt device tests with $df failures" }
    } else {
        Write-Host '  (no device attached, skipped)' -ForegroundColor Yellow
    }
}
finally {
    Pop-Location
}

Write-Host ''
if ($failures.Count -gt 0) {
    Write-Host "$($failures.Count) check(s) FAILED" -ForegroundColor Red
    $failures | ForEach-Object { Write-Host "  - $_" -ForegroundColor Red }
    exit 1
}
Write-Host 'all checks passed' -ForegroundColor Green
