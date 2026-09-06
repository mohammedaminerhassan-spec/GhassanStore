@echo off
title GhassanStore - START ALL
color 0A
cd /d "%~dp0"

echo.
echo  ===============================================
echo   GhassanStore - START ALL (1 file)
echo   1) Docker: redis -^> backend -^> nginx -^> cloudflare
echo   2) ngrok reserved domain -^> localhost:8088
echo   URL: https://uniformed-porous-idly.ngrok-free.dev
echo  ===============================================
echo.

REM -- 0. Docker daemon check --
docker info >nul 2>&1
if %errorlevel% neq 0 (
    echo [ERROR] Docker Desktop mashi khdam! Hel Docker Desktop 9bel w 3awd.
    pause
    exit /b 1
)
echo [OK] Docker khdam

REM -- 1. Stack (Neon DB, bla volumes) --
echo [1/3] docker compose up -d ...
docker compose up -d
if %errorlevel% neq 0 (
    echo [ERROR] compose up failed. Check: docker compose ps
    pause
    exit /b 1
)
echo [2/3] Waiting backend healthy (Neon)...
set TRIES=0
:waitloop
for /f %%s in ('docker inspect ghassanstore_backend --format "{{.State.Health.Status}}" 2^>nul') do set H=%%s
if "%H%"=="healthy" goto healthy
set /a TRIES+=1
if %TRIES% GEQ 30 (
    echo [ERROR] backend ma-healthy-ch. Check: docker logs ghassanstore_backend
    pause
    exit /b 1
)
timeout /t 5 /nobreak >nul
goto waitloop
:healthy
echo [OK] backend healthy

REM -- 2. ngrok reserved domain (same domain every restart) --
echo [3/3] Starting ngrok tunnel ...
tasklist /FI "IMAGENAME eq ngrok.exe" 2>NUL | find /I "ngrok.exe" >NUL
if %errorlevel%==0 (
    echo [OK] ngrok deja khdam - same URL stays active
) else (
    set "NGROK_BIN=ngrok.exe"
    if exist "%~dp0..\tools\ngrok.exe" set "NGROK_BIN=%~dp0..\tools\ngrok.exe"
    start "GhassanStore Tunnel" /MIN "%NGROK_BIN%" http --authtoken=3Iuxs8pR628QVxAXqDwVCEAC3UK_5bAN6uFYDAqxH5UZH17Zy --url=uniformed-porous-idly.ngrok-free.dev 8088
    timeout /t 12 /nobreak >nul
)

REM -- 3. Public check --
curl.exe -s -o NUL -w "public:%{http_code}" --max-time 60 https://uniformed-porous-idly.ngrok-free.dev/api/v1/health/live
echo.
echo.
echo  ===============================================
echo   SERVER READY: https://uniformed-porous-idly.ngrok-free.dev
echo   App (release APK) مربوطة بنفس الدومين.
echo  ===============================================
echo.
pause
