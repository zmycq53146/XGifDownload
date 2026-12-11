@echo off
rem Double-click entry point. Everything happens in package.ps1 next to this
rem file, which in turn runs scripts\verify.ps1.
rem ASCII-only on purpose: cmd renders UTF-8 text as mojibake on a GBK console.
setlocal
cd /d "%~dp0"

rem Double-clicking starts cmd with the script path on its command line; a run
rem from an existing terminal does not. Only the double-click case waits for a
rem key so the window does not vanish before the result can be read.
set "WAIT="
echo "%cmdcmdline%" | find /i "%~nx0" >nul && set "WAIT=1"

where powershell >nul 2>nul
if %ERRORLEVEL%==0 (
    powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0package.ps1" %*
) else (
    pwsh -NoProfile -File "%~dp0package.ps1" %*
)
set "CODE=%ERRORLEVEL%"

echo.
if not "%CODE%"=="0" (
    echo Package FAILED with exit code %CODE%.
) else (
    echo Package succeeded.
)
if defined WAIT pause
exit /b %CODE%
