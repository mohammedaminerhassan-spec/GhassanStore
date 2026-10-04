@echo off
title GhassanStore - Ngrok Live Traffic
color 0A
echo  ===============================================
echo   NGROK LIVE TRAFFIC - requests from app to server
echo   Dashboard: http://127.0.0.1:4040  (4 fresh requests waiting there NOW)
echo   Close this window any time - tunnel keeps running.
echo  ===============================================
echo.
if not exist "%~dp0logs\ngrok.log" (
    echo  [ERROR] log not found: %~dp0logs\ngrok.log
    echo  Is ngrok running? Check with: tasklist ^| findstr ngrok
    pause
    exit /b 1
)
explorer "http://127.0.0.1:4040/inspect/http"
powershell -NoProfile -ExecutionPolicy Bypass -Command "Get-Content '%~dp0logs\ngrok.log' -Tail 15 -Wait"
pause
