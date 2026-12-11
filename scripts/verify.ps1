# Verifies the project end to end and writes APKs to dist/.
#
#   powershell -File scripts/verify.ps1
#
# Producing an APK is a packaging run here, so the script bumps the version
# before building (see .cursor/rules/version-bump-on-package.mdc). Prefer the
# root entry point (package.bat / package.ps1), which just calls this script.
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

function Step($name) { Write-Host "`n=== $name ===" -ForegroundColor Cyan }
function Fail($msg) { Write-Host "  FAIL $msg" -ForegroundColor Red; $script:failures += $msg }
function Pass($msg) { Write-Host "  ok   $msg" -ForegroundColor Green }

# Writes UTF-8 without a BOM: both files are committed as BOM-less UTF-8 and a
# BOM here would show up as a diff on every run.
function Save-Text($path, $text) {
    [System.IO.File]::WriteAllText($path, $text, (New-Object System.Text.UTF8Encoding($false)))
}

# -Encoding UTF8 matters on Windows PowerShell 5.1, which would otherwise read a
# BOM-less README.md as ANSI and write the Chinese text back mangled.
function Read-Text($path) { Get-Content -LiteralPath $path -Raw -Encoding UTF8 }

# Producing an APK counts as packaging, so the version moves before every build:
# versionName's PATCH +1 (MAJOR/MINOR never move here) and versionCode +1.
# See .cursor/rules/version-bump-on-package.mdc.
function Update-Version {
    $script:bumped = @{}

    $gradleFile = Join-Path $Root 'app\build.gradle.kts'
    $text = Read-Text $gradleFile
    $script:bumped.GradleFile = $gradleFile
    $script:bumped.GradleText = $text

    $nameMatch = [regex]::Match($text, '(?m)^(\s*versionName\s*=\s*")(\d+)\.(\d+)\.(\d+)(")')
    if (-not $nameMatch.Success) { throw 'could not read versionName from app/build.gradle.kts' }
    $oldVersion = '{0}.{1}.{2}' -f $nameMatch.Groups[2].Value, $nameMatch.Groups[3].Value, $nameMatch.Groups[4].Value
    $newVersion = '{0}.{1}.{2}' -f $nameMatch.Groups[2].Value, $nameMatch.Groups[3].Value, ([int]$nameMatch.Groups[4].Value + 1)

    $codeMatch = [regex]::Match($text, '(?m)^(\s*versionCode\s*=\s*)(\d+)')
    if (-not $codeMatch.Success) { throw 'could not read versionCode from app/build.gradle.kts' }
    $oldCode = [int]$codeMatch.Groups[2].Value

    # Splice the digits in place rather than -replace, so nothing in the match
    # is ever interpreted as a regex replacement pattern.
    $text = $text.Remove($nameMatch.Index, $nameMatch.Length).Insert($nameMatch.Index,
        $nameMatch.Groups[1].Value + $newVersion + $nameMatch.Groups[5].Value)
    $codeMatch = [regex]::Match($text, '(?m)^(\s*versionCode\s*=\s*)(\d+)')
    $text = $text.Remove($codeMatch.Index, $codeMatch.Length).Insert($codeMatch.Index,
        $codeMatch.Groups[1].Value + ($oldCode + 1))
    Save-Text $gradleFile $text
    Pass "versionName $oldVersion -> $newVersion"
    Pass "versionCode $oldCode -> $($oldCode + 1)"

    # README points at the APK this run produces; keep that path on the version
    # of the files written to dist/ below, or the instructions go stale.
    $readme = Join-Path $Root 'README.md'
    if (Test-Path $readme) {
        $md = Read-Text $readme
        $mdNew = [regex]::Replace($md, 'XGifDownloader-\d+\.\d+\.\d+-', "XGifDownloader-$newVersion-")
        if ($mdNew -ne $md) {
            $script:bumped.ReadmeFile = $readme
            $script:bumped.ReadmeText = $md
            Save-Text $readme $mdNew
            Pass "README.md APK paths -> $newVersion"
        } else {
            Write-Host '  (README.md has no versioned APK path, nothing to sync)' -ForegroundColor DarkGray
        }
    }

    return $newVersion
}

# A failed build must not burn a version number or leave README pointing at an
# APK that was never written, so the bump is undone unless everything passed.
function Undo-VersionBump($abandonedVersion) {
    if (-not $script:bumped) { return }
    if ($script:bumped.GradleText) { Save-Text $script:bumped.GradleFile $script:bumped.GradleText }
    if ($script:bumped.ReadmeText) { Save-Text $script:bumped.ReadmeFile $script:bumped.ReadmeText }
    # dist/ may already hold APKs of the version being abandoned; keep it on the
    # version build.gradle.kts actually reports.
    $dist = Join-Path $Root 'dist'
    if ($abandonedVersion -and (Test-Path $dist)) {
        Get-ChildItem (Join-Path $dist "XGifDownloader-$abandonedVersion-*.apk") -ErrorAction SilentlyContinue |
            ForEach-Object { Remove-Item $_.FullName -Force }
    }
    Write-Host '  version bump rolled back (packaging did not pass)' -ForegroundColor Yellow
}

Step 'Bump version'
try {
    $Version = Update-Version
} catch {
    # Nothing was built yet; undo whatever half of the bump landed.
    Undo-VersionBump $Version
    throw
}
Write-Host "building $Version" -ForegroundColor DarkGray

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
catch {
    Undo-VersionBump $Version
    throw
}
finally {
    Pop-Location
}

Write-Host ''
if ($failures.Count -gt 0) {
    Write-Host "$($failures.Count) check(s) FAILED" -ForegroundColor Red
    $failures | ForEach-Object { Write-Host "  - $_" -ForegroundColor Red }
    Undo-VersionBump $Version
    exit 1
}

# Only a fully verified build reaches dist/: a failed run leaves the previous
# APKs in place instead of clearing the folder for a version that got rolled back.
Push-Location $Root
try {
    Step 'Publish to dist/'
    $relApk = 'app\build\outputs\apk\release\app-release.apk'
    $dbgApk = 'app\build\outputs\apk\debug\app-debug.apk'
    New-Item -ItemType Directory -Force -Path 'dist' | Out-Null
    # dist/ is not an archive: only the version just built stays, because a stale
    # APK next to the current one gets picked by mistake when installing.
    Get-ChildItem 'dist\*.apk' |
        Where-Object { $_.Name -notlike "XGifDownloader-$Version-*.apk" } |
        ForEach-Object {
            Remove-Item $_.FullName -Force
            Write-Host "  removed stale $($_.Name)" -ForegroundColor DarkGray
        }
    Copy-Item $relApk "dist\XGifDownloader-$Version-release.apk" -Force
    Copy-Item $dbgApk "dist\XGifDownloader-$Version-debug.apk" -Force
    Get-ChildItem 'dist\*.apk' | ForEach-Object {
        Pass ("{0}  {1:N1} MB" -f $_.Name, ($_.Length / 1MB))
    }
}
catch {
    Undo-VersionBump $Version
    Write-Host "  FAIL could not write dist/: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
finally {
    Pop-Location
}

Write-Host 'all checks passed' -ForegroundColor Green
# Explicit, so callers (package.ps1) do not inherit the last native command's
# exit code.
exit 0
