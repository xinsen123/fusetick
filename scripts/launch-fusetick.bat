@echo off
title FuseTick 26.3 Client
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0dev-client.ps1" -IncludeSodium
if errorlevel 1 (
    echo.
    echo [FuseTick] Launch failed with exit code %errorlevel%.
    pause
)
