@echo off
setlocal
pushd "%~dp0" || exit /b 1

if "%~1"=="" goto install
if /i "%~1"=="build" goto build
if /i "%~1"=="install" goto install
if /i "%~1"=="clean" goto clean
if /i "%~1"=="release" goto release
echo Usage: %~nx0 [build ^| install ^| release ^| clean]
endlocal & exit /b 2

:build
call gradlew.bat :app:assembleDebug
goto finish

:install
call gradlew.bat :app:installDebug
goto finish

:clean
call gradlew.bat clean
goto finish

:release
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\release.ps1"

:finish
set "exit_code=%errorlevel%"
popd
endlocal & exit /b %exit_code%
