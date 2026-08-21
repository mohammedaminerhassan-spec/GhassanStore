@echo off
title GhassanStore Server - STOP
color 0C

echo.
echo  Stopping tunnel + backend...
taskkill /F /IM ngrok.exe >nul 2>&1
docker compose stop
echo.
echo  [OK] Server w9ef. (Domain dyalk thabit — start-server.bat w rj3!)
echo.
pause
