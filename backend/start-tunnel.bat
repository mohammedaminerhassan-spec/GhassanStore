@echo off
title GhassanStore - Cloudflare Tunnel
color 0B

echo.
echo  =====================================
echo   GhassanStore - Cloudflare Tunnel
echo   Backend LOCAL: http://localhost:8080
echo   URL public: https://xxxx.trycloudflare.com
echo  =====================================
echo.
echo [INFO] Daba ghitbyan URL public dyalek...
echo [INFO] Hamel dak URL w hott f NetworkConfig.kt dyalek.
echo.

REM Quick tunnel - ma7tajx account, yatibyan URL f terminal
cloudflared.exe tunnel --url http://localhost:8080

echo.
echo Tunnel wqef.
pause
