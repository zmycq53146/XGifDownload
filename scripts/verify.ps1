# Verifies the project end to end and writes APKs to dist/.
#
#   powershell -File scripts/verify.ps1
#
# Exits non-zero if any check fails.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$Root = Split-Path -Parent $PSScriptRoot

# The toolchain is located at run time so this script is not tied to one
# machine. JAVA_HOME has to be exported; the Android SDK is taken from the
# environment, or from local.properties, which AGP reads anyway.
if (-not $env:JAVA_HOME) {
    throw 'JAVA_HOME is not set. Point it at a JDK 17 install (Android Studio ships one under jbr).'
}

$Sdk = $env:ANDROID_HOME
if (-not $Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (-not $Sdk) {
    $localProps = Join-Path $Root 'local.properties'
    if (Test-Path $localProps) {
        $raw = ([regex]::Match((Get-Content $localProps -Raw), '(?m)^\s*sdk\.dir\s*=\s*(.+?)\s*$')).Groups[1].Value
        # .properties escapes the separator and the drive colon
        if ($raw) { $Sdk = $raw -replace '\\(.)', '$1' -replace '^([A-Za-z])\|', '$1:' }
    }
}
if (-not $Sdk) {
    throw 'Android SDK not found. Set ANDROID_HOME, or add sdk.dir to local.properties.'
}
if (-not (Test-Path $Sdk)) { throw "Android SDK path does not exist: $Sdk" }
$env:ANDROID_HOME = $Sdk
$env:ANDROID_SDK_ROOT = $Sdk

# Build tools are not pinned: use whichever version the SDK has installed.
$BuildTools = Get-ChildItem (Join-Path $Sdk 'build-tools') -Directory -ErrorAction SilentlyContinue |
    Where-Object { Test-Path (Join-Path $_.FullName 'apksigner.bat') } |
    Sort-Object -Property @{ Expression = { try { [version]($_.Name -replace '[^0-9.].*$', '') } catch { [version]'0.0' } } } -Descending |
    Select-Object -First 1
if (-not $BuildTools) { throw "no build-tools with apksigner found under $Sdk\build-tools" }

# The wrapper is committed so everyone builds with the same Gradle version.
$gradle = Join-Path $Root 'gradlew.bat'
if (-not (Test-Path $gradle)) {
    $onPath = Get-Command gradle -ErrorAction SilentlyContinue
    if (-not $onPath) { throw 'Neither gradlew.bat nor gradle on PATH was found.' }
    $gradle = $onPath.Source
}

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
    $python = (Get-Command python -ErrorAction SilentlyContinue).Source
    if (-not $python) {
        Write-Host '  (python not on PATH, skipped)' -ForegroundColor Yellow
    } elseif (Test-Path $fixtures) {
        $out = & $python 'scripts\verify_gif.py' $fixtures 2>&1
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
        $sig = & (Join-Path $BuildTools.FullName 'apksigner.bat') verify --print-certs $apk 2>&1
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
    $adb = Join-Path $Sdk 'platform-tools\adb.exe'
    # adb can hang for minutes on a half-registered emulator endpoint, so the
    # probe is bounded rather than trusted to return.
    $devices = @()
    if (Test-Path $adb) {
        # adb writes its daemon banner to stderr and can hang for minutes on a
        # half-registered emulator endpoint, so both streams are captured and the
        # probe is bounded rather than trusted to return.
        $probe = Start-Job { param($exe) & cmd /c "`"$exe`" devices 2>&1" } -ArgumentList $adb
        if (Wait-Job $probe -Timeout 20) {
            $devices = Receive-Job $probe | Where-Object { $_ -match '\sdevice$' }
        } else {
            Write-Host '  (adb did not answer within 20s, skipped)' -ForegroundColor Yellow
        }
        Remove-Job $probe -Force -ErrorAction SilentlyContinue
    }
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
