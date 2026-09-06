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

echo [2/4] Stopping docker stack ...
docker compose down
if %errorlevel% neq 0 (
    echo [WARN] compose down failed.
    pause
    exit /b 1
)
echo [OK] containers stopped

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
