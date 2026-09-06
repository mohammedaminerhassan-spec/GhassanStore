@echo off
title GhassanStore - STOP ALL
color 0C
REM -- Locate backend dir (works even if this .bat was copied to Desktop) --
set "COMPOSE_DIR=%~dp0"
if exist "%COMPOSE_DIR%docker-compose.yml" goto dirfound
if exist "%COMPOSE_DIR%backend\docker-compose.yml" set "COMPOSE_DIR=%COMPOSE_DIR%backend\" & goto dirfound
set "COMPOSE_DIR=C:\Users\Ghassan PC\Documents\Ghassanstore v1\backend\"
:dirfound
cd /d "%COMPOSE_DIR%"

echo.
echo  ===============================================
echo   GhassanStore - STOP ALL (1 file)
echo   1) ngrok tunnel OFF
echo   2) Docker stack OFF (backend+nginx+redis+cloudflare)
echo   Domain thabit: start-all.bat w rj3 b nafs domaine.
echo  ===============================================
echo.

echo [1/4] Stopping ngrok + cloudflared tunnels ...
taskkill /F /IM ngrok.exe >nul 2>&1
taskkill /F /IM cloudflared.exe >nul 2>&1
echo [OK] tunnels w9fo

echo [2/4] Stopping docker stack ...
docker compose down
if %errorlevel% neq 0 (
    echo [WARN] compose down failed - check Docker Desktop.
    pause
    exit /b 1
)
echo [OK] containers w9fo

echo [3/4] Freeing WSL RAM (vmmem) ...
wsl --shutdown >nul 2>&1
echo [OK] vmmem freed

echo [4/4] Quitting Docker Desktop (frees ~2-3GB RAM) ...
taskkill /F /IM "Docker Desktop.exe" >nul 2>&1
timeout /t 5 /nobreak >nul
taskkill /F /IM com.docker.backend.exe >nul 2>&1
echo [OK] Docker Desktop w9ef
echo.
echo  [OK] Kolxi w9ef (images ba9in, data f Neon ma mstch).
echo  Bax trj3: double-click "run server" (kaych3l Docker بوحدو).
echo.
pause
