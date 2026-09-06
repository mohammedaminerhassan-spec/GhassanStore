@echo off
title GhassanStore - Cloudflare Tunnel
color 0B

echo.
echo  =====================================
echo   GhassanStore - Cloudflare Tunnel
echo   Nginx LOCAL (edge): http://localhost:8088
echo   Backend direct: http://localhost:8080 (bypass rate-limit, dev only)
echo   URL public: https://xxxx.trycloudflare.com
echo  =====================================
echo.
echo [INFO] Daba ghitbyan URL public dyalek...
echo [INFO] Hamel dak URL w hott f gradle.properties DEBUG_BASE_URL + backend BASE_URL.
echo [INFO] Tunnel kaypointi l Nginx 8088 bach rate-limits yb9aw khdamin.
echo.

REM Quick tunnel - ma7tajx account, yatibyan URL f terminal
REM P0 FIX: point to nginx:8088 (edge) not backend:8080, sinon rate-limit bypass
cloudflared.exe tunnel --url http://localhost:8088

echo.
echo Tunnel wqef.
pause
