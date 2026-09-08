@echo off
title GhassanStore Server
color 0A
set COMPOSE_DIR=%~dp0
if exist "%COMPOSE_DIR%docker-compose.yml" goto dirfound
set COMPOSE_DIR=C:\Users\Ghassan PC\Documents\Ghassanstore v1\backend\
:dirfound
cd /d "%COMPOSE_DIR%"
if not exist "docker-compose.yml" (
    echo [ERROR] docker-compose.yml not found
    pause
    exit /b 1
)
set NGROK_BIN=%COMPOSE_DIR%..\tools\ngrok.exe
if not exist "%NGROK_BIN%" set NGROK_BIN=%COMPOSE_DIR%..\..\tools\ngrok.exe
if not exist "%NGROK_BIN%" set NGROK_BIN=C:\Users\Ghassan PC\Documents\tools\ngrok.exe
if not exist "%NGROK_BIN%" set NGROK_BIN=ngrok.exe

echo.
echo  ===============================================
echo   GhassanStore Server - START
echo   URL: https://uniformed-porous-idly.ngrok-free.dev
echo  ===============================================
echo.

docker info >nul 2>&1
if %errorlevel%==0 goto dockerok
echo [INFO] Starting Docker Desktop, please wait...
start "" "C:\Program Files\Docker\Docker\Docker Desktop.exe" >nul 2>&1
set DTRIES=0
:dockerwait
timeout /t 10 /nobreak >nul
docker info >nul 2>&1
if %errorlevel%==0 goto dockerok
set /a DTRIES+=1
if %DTRIES% GEQ 24 (
    echo [ERROR] Docker did not start. Open Docker Desktop manually.
    pause
    exit /b 1
)
goto dockerwait
:dockerok
echo [OK] Docker running

echo [1/3] docker compose up -d ...
docker compose up -d
if %errorlevel% neq 0 (
    echo [ERROR] compose up failed.
    pause
    exit /b 1
)
echo [2/3] Waiting backend healthy ...
set TRIES=0
:waitloop
for /f %%s in ('docker inspect ghassanstore_backend --format "{{.State.Health.Status}}" 2^>nul') do set H=%%s
if "%H%"=="healthy" goto healthy
set /a TRIES+=1
if %TRIES% GEQ 30 (
    echo [ERROR] backend not healthy. Check docker logs.
    pause
    exit /b 1
)
timeout /t 5 /nobreak >nul
goto waitloop
:healthy
echo [OK] backend healthy

echo [3/3] Starting ngrok tunnel ...
tasklist /FI "IMAGENAME eq ngrok.exe" 2>NUL | find /I "ngrok.exe" >NUL
if %errorlevel%==0 (
    echo [OK] ngrok already running - showing existing tunnel window
    echo      (Web Interface: http://127.0.0.1:4040)
) else (
    start "GhassanStore Tunnel" "%NGROK_BIN%" http --authtoken=3Iuxs8pR628QVxAXqDwVCEAC3UK_5bAN6uFYDAqxH5UZH17Zy --url=uniformed-porous-idly.ngrok-free.dev 8088
    timeout /t 12 /nobreak >nul
)

curl.exe -s -o NUL -w "public:%%{http_code}" --max-time 60 https://uniformed-porous-idly.ngrok-free.dev/api/v1/health/live
echo.
echo.
echo  ===============================================
echo   SERVER READY: https://uniformed-porous-idly.ngrok-free.dev
echo  ===============================================
echo.
pause
