@echo off
title GhassanStore - STOP ALL
color 0C
cd /d "%~dp0"

echo.
echo  ===============================================
echo   GhassanStore - STOP ALL (1 file)
echo   1) ngrok tunnel OFF
echo   2) Docker stack OFF (backend+nginx+redis+cloudflare)
echo   Domain thabit: start-all.bat w rj3 b nafs domaine.
echo  ===============================================
echo.

echo [1/2] Stopping ngrok tunnel ...
taskkill /F /IM ngrok.exe >nul 2>&1
echo [OK] tunnel w9ef

echo [2/2] Stopping docker stack ...
docker compose down
if %errorlevel% neq 0 (
    echo [WARN] compose down failed - check Docker Desktop.
    pause
    exit /b 1
)
echo.
echo  [OK] Kolxi w9ef (images ba9in, data f Neon ma mstch).
echo  Bax trj3: start-all.bat
echo.
pause
