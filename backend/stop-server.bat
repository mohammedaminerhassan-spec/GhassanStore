@echo off
title GhassanStore Server Stop
color 0C
set COMPOSE_DIR=%~dp0
if exist "%COMPOSE_DIR%docker-compose.yml" goto dirfound
set COMPOSE_DIR=C:\Users\Ghassan PC\Documents\Ghassanstore v1\backend\
:dirfound
cd /d "%COMPOSE_DIR%"

echo.
echo  ===============================================
echo   GhassanStore Server - STOP
echo  ===============================================
echo.

echo [1/4] Stopping tunnels ...
taskkill /F /IM ngrok.exe >nul 2>&1
taskkill /F /IM cloudflared.exe >nul 2>&1
echo [OK] tunnels stopped

echo DIR: %COMPOSE_DIR%
echo [2/4] Stopping docker stack ...
docker info >nul 2>&1
if %errorlevel% neq 0 (
    echo [INFO] Docker daemon already off - nothing running, skipping.
    goto aftercompose
)
docker compose down
for /f %%c in ('docker ps -q 2^nul') do set ANYLEFT=1
if defined ANYLEFT (
    echo [WARN] some containers still running - forcing stop ...
    docker stop ghassanstore_backend ghassanstore_nginx ghassanstore_redis ghassanstore_cloudflare >nul 2>&1
    docker ps -q
) else (
    echo [OK] containers stopped - docker ps is empty
)
:aftercompose

echo [3/4] Freeing WSL RAM ...
wsl --shutdown >nul 2>&1
echo [OK] memory freed

echo [4/4] Quitting Docker Desktop ...
taskkill /F /IM "Docker Desktop.exe" >nul 2>&1
timeout /t 5 /nobreak >nul
taskkill /F /IM com.docker.backend.exe >nul 2>&1
echo [OK] Docker Desktop stopped
echo.
echo  To start again: double-click run-server on Desktop.
echo.
pause
