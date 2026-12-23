@echo off
setlocal enabledelayedexpansion
chcp 65001 >nul

title ShadowCloud Builder
cd /d "%~dp0"

set "PROJECT_DIR=%~dp0ShadowCloudApp"
set "OUT_APK=%~dp0ShadowCloud.apk"
set "BUILD_TASK=:app:assembleRelease"
set "APK_REL=app\build\outputs\apk\release\app-release.apk"

if /i "%~1"=="debug" (
    set "BUILD_TASK=:app:assembleDebug"
    set "APK_REL=app\build\outputs\apk\debug\app-debug.apk"
)

echo ==================================================
echo   ShadowCloud APK Builder (%BUILD_TASK%)
echo ==================================================
echo.

:: 1. Find JDK 17 or 21
set "FOUND_JDK="
if exist "C:\Program Files\Java\jdk-21*" (
    for /d %%D in ("C:\Program Files\Java\jdk-21*") do set "FOUND_JDK=%%D"
)
if not defined FOUND_JDK if exist "C:\Program Files\Java\jdk-17*" (
    for /d %%D in ("C:\Program Files\Java\jdk-17*") do set "FOUND_JDK=%%D"
)
if not defined FOUND_JDK if exist "C:\Program Files\Eclipse Adoptium\jdk-21*" (
    for /d %%D in ("C:\Program Files\Eclipse Adoptium\jdk-21*") do set "FOUND_JDK=%%D"
)
if not defined FOUND_JDK if defined JAVA_HOME (
    set "FOUND_JDK=%JAVA_HOME%"
)
if not defined FOUND_JDK (
    echo [ERROR] JDK 17 or 21 not found.
    pause
    exit /b 1
)
set "JAVA_HOME=%FOUND_JDK%"
set "PATH=%JAVA_HOME%\bin;%PATH%"
echo [OK] JAVA_HOME=%JAVA_HOME%

:: 2. Find Android SDK (checks D:\Progs\AndroidSdk first!)
set "SDK_DIR="
if exist "D:\Progs\AndroidSdk\platforms" set "SDK_DIR=D:\Progs\AndroidSdk"
if not defined SDK_DIR if defined ANDROID_HOME if exist "%ANDROID_HOME%\platforms" set "SDK_DIR=%ANDROID_HOME%"
if not defined SDK_DIR if defined ANDROID_SDK_ROOT if exist "%ANDROID_SDK_ROOT%\platforms" set "SDK_DIR=%ANDROID_SDK_ROOT%"
if not defined SDK_DIR if exist "%LOCALAPPDATA%\Android\Sdk\platforms" set "SDK_DIR=%LOCALAPPDATA%\Android\Sdk"

if not defined SDK_DIR (
    echo [ERROR] Android SDK not found. Set ANDROID_HOME or install it to D:\Progs\AndroidSdk.
    pause
    exit /b 1
)

set "ANDROID_HOME=%SDK_DIR%"
set "ANDROID_SDK_ROOT=%SDK_DIR%"
echo [OK] ANDROID_HOME=%ANDROID_HOME%

set "SDK_ESCAPED=%SDK_DIR:\=/%"
> "%PROJECT_DIR%\local.properties" echo sdk.dir=%SDK_ESCAPED%

:: 3. Build APK using gradlew.bat
echo [OK] Using Gradle wrapper: %PROJECT_DIR%\gradlew.bat
echo.

pushd "%PROJECT_DIR%"
call "%PROJECT_DIR%\gradlew.bat" %BUILD_TASK% --no-daemon --stacktrace
set "BUILD_ERR=%ERRORLEVEL%"
popd

if not "%BUILD_ERR%"=="0" (
    echo.
    echo [ERROR] Build failed with code %BUILD_ERR%.
    pause
    exit /b %BUILD_ERR%
)

copy /y "%PROJECT_DIR%\%APK_REL%" "%OUT_APK%" >nul
echo.
echo ==================================================
echo   [SUCCESS] ShadowCloud APK built:
echo   %OUT_APK%
echo ==================================================
pause
