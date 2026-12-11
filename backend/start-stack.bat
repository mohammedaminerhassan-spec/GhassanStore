@echo off
REM ---------------------------------------------------------------------------
REM Starts the whole GhassanStore stack on this PC: postgres, redis, pgbouncer,
REM nginx, the backend and the ngrok tunnel. The cloudflared QUICK tunnel is
REM OFF by default (E-29: it publishes a second public URL nobody asked for);
REM set GHASSAN_ENABLE_CF_QUICK=1 before running to also start it.
REM Run it after a reboot, or whenever Docker Desktop was closed.
REM
REM The server lives on this machine, so the app only works while this PC is
REM on and Docker Desktop is running.
REM ---------------------------------------------------------------------------
setlocal
cd /d "%~dp0"

echo [1/4] Waiting for Docker Desktop ...
:wait
docker info >nul 2>&1 && goto dockerready
timeout /t 3 >nul
goto wait
:dockerready
echo       Docker is up.

echo [2/4] Starting the stack ...
if "%GHASSAN_ENABLE_CF_QUICK%"=="1" (
  docker compose --profile ngrok-tunnel --profile cloudflare-quick up -d
) else (
  docker compose --profile ngrok-tunnel up -d
)
if errorlevel 1 goto failed

echo [3/4] Waiting for the backend to answer ...
set /a tries=0
:probe
set /a tries+=1
for /f "delims=" %%r in ('curl -s -o NUL -w "%%{http_code}" http://127.0.0.1:8088/api/v1/health/live') do set code=%%r
if "%code%"=="200" goto healthy
if %tries% gtr 30 goto nothealthy
timeout /t 2 >nul
goto probe

:healthy
echo       Backend is healthy.
goto urls

:nothealthy
echo       The backend did not answer in time, check: docker compose logs backend
goto urls

:urls
echo [4/4] Public URLs
echo       ngrok      : https://uniformed-porous-idly.ngrok-free.dev
if "%GHASSAN_ENABLE_CF_QUICK%"=="1" (
  set "CFURL="
  for /f "usebackq delims=" %%u in (`powershell -NoProfile -Command "$m = (docker logs ghassanstore_cloudflare_quick 2>&1 | Select-String -Pattern 'https://[a-z0-9-]+\.trycloudflare\.com' | Select-Object -Last 1); if ($m) { $m.Matches[0].Value }"`) do set "CFURL=%%u"
  if defined CFURL echo       cloudflared: %CFURL%
)
echo.
echo       The APK is built against the ngrok URL, so it keeps working as is.
echo       Keep this window open, or run the script again after a reboot.
goto done

:failed
echo       docker compose failed, see the output above.

:done
endlocal
pause
