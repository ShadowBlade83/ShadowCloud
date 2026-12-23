@echo off
setlocal EnableExtensions
title ShadowCloud Desktop Build

echo ========================================
echo   ShadowCloud Desktop (Windows x64)
echo ========================================

where cargo >nul 2>&1
if errorlevel 1 (
    echo [ERROR] Rust/Cargo not found. Install from https://rustup.rs
    pause
    exit /b 1
)

cd /d "%~dp0desktop"
echo [INFO] Building release binary...
cargo build --release
if errorlevel 1 (
    echo [ERROR] Desktop build failed.
    pause
    exit /b 1
)

copy /Y "%~dp0desktop\target\release\shadowcloud.exe" "%~dp0ShadowCloud-windows-x64.exe" >nul
if errorlevel 1 (
    echo [ERROR] Failed to copy executable.
    pause
    exit /b 1
)

echo.
echo [OK] Build complete: %~dp0ShadowCloud-windows-x64.exe
echo.
pause
