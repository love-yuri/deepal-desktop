@echo off
rem Auto-detect deepal-amap. Use -no-amap or --no-amap to force the standalone desktop.
setlocal
pushd "%~dp0"
if errorlevel 1 exit /b 1

powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0android\build.ps1" %*
set "build_exit=%ERRORLEVEL%"
popd
if not "%build_exit%"=="0" (
  echo [ERROR] Android build failed. See the messages above.
  exit /b %build_exit%
)
exit /b 0
