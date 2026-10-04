@echo off
title GhassanStore - Tunnel Watchdog
color 0E
echo  ===============================================
echo   Tunnel watchdog: ngrok reserved domain
echo   https://uniformed-porous-idly.ngrok-free.dev -^> localhost:8088
echo   Checks every 60s, restarts ngrok on failure.
echo   Auth: ngrok.yml config (never put tokens in files).
echo   Keep this window MINIMIZED, do not close.
echo  ===============================================
set "NGROK_BIN=%~dp0tools\ngrok.exe"
set "URL=https://uniformed-porous-idly.ngrok-free.dev/api/v1/health/live"
:loop
curl.exe -s -o NUL -w "%%{http_code}" --max-time 25 "%URL%" > "%TEMP%\tunwatch.txt" 2>nul
set /p CODE=<"%TEMP%\tunwatch.txt"
if "%CODE%"=="200" (
    echo [%date% %time%] tunnel OK
) else (
    echo [%date% %time%] tunnel FAIL (code=%CODE%) - restarting ngrok...
    taskkill /F /IM ngrok.exe >nul 2>&1
    timeout /t 3 /nobreak >nul
    start "GhassanStore Tunnel" /MIN "%NGROK_BIN%" http --url=uniformed-porous-idly.ngrok-free.dev 8088 --log="%~dp0logs\ngrok.log" --log-level=info
    timeout /t 15 /nobreak >nul
)
timeout /t 60 /nobreak >nul
goto loop
