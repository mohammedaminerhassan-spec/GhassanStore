@echo off
title GhassanStore Logs
color 0B
set COMPOSE_DIR=%~dp0
if exist "%COMPOSE_DIR%docker-compose.yml" goto dirfound
set COMPOSE_DIR=C:\Users\Ghassan PC\Documents\Ghassanstore v1\backend\
:dirfound
cd /d "%COMPOSE_DIR%"

echo.
echo  ===============================================
echo   GhassanStore - LIVE LOGS (success + failures)
echo   backend (WARN/ERROR = failures) + nginx (status codes)
echo   Ngrok requests: http://127.0.0.1:4040
echo  ===============================================
echo.
docker compose logs -f --tail 30 backend nginx
pause
