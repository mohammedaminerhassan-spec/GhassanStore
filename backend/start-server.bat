@echo off
title GhassanStore Server - START
color 0A

echo.
echo  ===============================================
echo    GhassanStore Backend + Permanent Tunnel
echo    URL: https://finalize-broadcast-joyous.ngrok-free.dev
echo  ===============================================
echo.

REM ── 1. Check Docker ──
docker info >nul 2>&1
if %errorlevel% neq 0 (
    echo [ERROR] Docker mashi khdam! Hel Docker Desktop 9del.
    pause
    exit /b 1
)
echo [OK] Docker khdam

REM ── 2. Start backend container ──
echo [1/2] Starting backend (port 8080)...
docker compose up -d
if %errorlevel% neq 0 (
    echo [ERROR] Backend ma-startach! Check: docker logs ghassanstore_backend
    pause
    exit /b 1
)

REM ── 3. Start ngrok tunnel (fixed domain) ──
echo [2/2] Starting tunnel...
tasklist /FI "IMAGENAME eq ngrok.exe" 2>NUL | find /I "ngrok.exe" >NUL
if %errorlevel%==0 (
    echo [OK] Tunnel deja khdam — same URL stays active
) else (
    start "GhassanStore Tunnel" /MIN ngrok.exe http --url=finalize-broadcast-joyous.ngrok-free.dev 8080
    timeout /t 5 /nobreak >nul
)

echo.
echo  ===============================================
echo    SERVER READY!
echo    https://finalize-broadcast-joyous.ngrok-free.dev/api/v1/health
echo  ===============================================
echo.
echo  Test: curl https://finalize-broadcast-joyous.ngrok-free.dev/api/v1/health
echo.
pause
