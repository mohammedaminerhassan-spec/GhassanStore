@echo off
title GhassanStore Server - START
color 0A

echo.
echo  ===============================================
echo    GhassanStore Backend + Permanent Tunnel
echo    URL: https://uniformed-porous-idly.ngrok-free.dev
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
REM Must target nginx:8088 (edge) so rate limits apply; never backend:8080 directly.
echo [2/2] Starting tunnel...
tasklist /FI "IMAGENAME eq ngrok.exe" 2>NUL | find /I "ngrok.exe" >NUL
if %errorlevel%==0 (
    echo [OK] Tunnel deja khdam — same URL stays active
) else (
    set "NGROK_BIN=ngrok.exe"
    if exist "%~dp0..\tools\ngrok.exe" set "NGROK_BIN=%~dp0..\tools\ngrok.exe"
    REM authtoken required for permanent domain to resolve — without it DNS fails
    start "GhassanStore Tunnel" /MIN "%NGROK_BIN%" http --authtoken=3Iuxs8pR628QVxAXqDwVCEAC3UK_5bAN6uFYDAqxH5UZH17Zy --url=uniformed-porous-idly.ngrok-free.dev 8088
    timeout /t 8 /nobreak >nul
)

echo.
echo  ===============================================
echo    SERVER READY!
echo    https://uniformed-porous-idly.ngrok-free.dev/api/v1/health
echo  ===============================================
echo.
echo  Test: curl https://uniformed-porous-idly.ngrok-free.dev/api/v1/health
echo.
pause
