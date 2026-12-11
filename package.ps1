# One-click packaging for XGifDownloader.
#
#   powershell -File package.ps1          (or double-click package.bat)
#
# The work lives in scripts/verify.ps1: it bumps versionName / versionCode,
# builds and tests, writes dist/ and syncs the APK paths in README.md. This
# entry point only wraps it so there is a single packaging path to maintain.
# Kept ASCII-only on purpose: Windows PowerShell 5.1 reads BOM-less scripts as
# ANSI, so non-ASCII output here would come out garbled.
$ErrorActionPreference = 'Stop'

$Root = $PSScriptRoot
$verify = Join-Path (Join-Path $Root 'scripts') 'verify.ps1'
if (-not (Test-Path $verify)) { throw 'scripts\verify.ps1 not found next to package.ps1' }

Write-Host 'XGifDownloader: one-click package' -ForegroundColor Cyan
Write-Host '  bump version -> build + test -> dist/ -> sync README paths' -ForegroundColor DarkGray

$code = 1
try {
    & $verify
    $code = $LASTEXITCODE
    if ($null -eq $code) { $code = 0 }
} catch {
    Write-Host "  FAIL $($_.Exception.Message)" -ForegroundColor Red
    $code = 1
}

if ($code -ne 0) {
    Write-Host ''
    Write-Host "package failed (exit $code)" -ForegroundColor Red
    exit $code
}

$Version = ([regex]::Match(
    (Get-Content (Join-Path $Root 'app\build.gradle.kts') -Raw -Encoding UTF8),
    'versionName\s*=\s*"([^"]+)"'
)).Groups[1].Value

Write-Host ''
Write-Host "package done: v$Version" -ForegroundColor Green
Get-ChildItem (Join-Path $Root 'dist\*.apk') | ForEach-Object { Write-Host "  dist\$($_.Name)" }
Write-Host ''
Write-Host "install: adb install -r dist\XGifDownloader-$Version-release.apk"
exit 0
