@echo off
setlocal EnableExtensions

rem Build and install the debug app on the connected Android device.
rem Usage: install-debug.bat [device-serial]

cd /d "%~dp0"

set "DEVICE_SERIAL=%~1"
if not defined DEVICE_SERIAL (
    for /f "tokens=1" %%D in ('adb devices ^| findstr /v /C:"List of devices attached"') do (
        if not defined DEVICE_SERIAL set "DEVICE_SERIAL=%%D"
    )
)

if not defined DEVICE_SERIAL (
    echo [ERROR] No connected Android device was found.
    echo Connect the device, accept its USB-debugging prompt, then run this file again.
    exit /b 1
)

adb -s "%DEVICE_SERIAL%" get-state 2>nul | findstr /C:"device" >nul
if errorlevel 1 (
    echo [ERROR] Device "%DEVICE_SERIAL%" is not ready for ADB.
    exit /b 1
)

echo [1/3] Building the debug APK...
call gradlew.bat --no-daemon --console=plain :app:assembleDebug
if errorlevel 1 (
    echo [ERROR] Debug build failed.
    exit /b 1
)

set "APK_PATH=%CD%\app\build\outputs\apk\debug\app-debug.apk"
if not exist "%APK_PATH%" (
    echo [ERROR] APK not found at "%APK_PATH%".
    exit /b 1
)

echo [2/3] Installing on device "%DEVICE_SERIAL%"...
adb -s "%DEVICE_SERIAL%" install -r "%APK_PATH%"
if errorlevel 1 (
    echo [ERROR] APK installation failed.
    exit /b 1
)

echo [3/3] Launching ReadFlow...
adb -s "%DEVICE_SERIAL%" shell am start -W -n com.example.readflow/.MainActivity
if errorlevel 1 (
    echo [ERROR] ReadFlow was installed, but could not be launched.
    exit /b 1
)

echo.
echo [OK] ReadFlow was built, installed, and launched on "%DEVICE_SERIAL%".
exit /b 0
