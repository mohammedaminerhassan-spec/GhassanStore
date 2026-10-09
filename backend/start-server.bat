@echo off
title GhassanStore - START ALL
color 0A
cd /d "%~dp0"

rem ============================================================================
rem  Public URLs:
rem    PRIMARY  - Cloudflare named tunnel, bound to your own domain
rem                (needs TUNNEL_TOKEN in backend\.env; set the tunnel's
rem                 Public Hostname to  api.<domain>  ->  http://nginx:80)
rem    FALLBACK - ngrok reserved domain, a separate hostname, never the same one
rem
rem  No credentials live in this file. The ngrok authtoken belongs in
rem  %USERPROFILE%\ngrok\ngrok.yml  (create it with:  ngrok config add-authtoken <token>)
rem  or in the NGROK_AUTHTOKEN environment variable.
rem ============================================================================

set "PRIMARY_DOMAIN=api.ghassanstore.ma"
set "FALLBACK_DOMAIN=uniformed-porous-idly.ngrok-free.dev"
set "HEALTH_PATH=/api/v1/health/live"

set "NGROK_BIN=%~dp0tools\ngrok.exe"
if not exist "%NGROK_BIN%" set "NGROK_BIN=%~dp0..\tools\ngrok.exe"
if not exist "%NGROK_BIN%" set "NGROK_BIN=ngrok.exe"

echo.
echo  ===============================================
echo   GhassanStore - START ALL
echo   docker : redis -^> backend -^> nginx -^> cloudflare
echo   cloudflare (PRIMARY) : https://%PRIMARY_DOMAIN%
echo   ngrok     (FALLBACK) : https://%FALLBACK_DOMAIN%
echo  ===============================================
echo.

docker info >nul 2>&1
if %errorlevel% neq 0 (
    echo [ERROR] Docker Desktop mashi khdam! Hel Docker Desktop 9bel w 3awd.
    pause
    exit /b 1
)
echo [OK] Docker khdam

echo [1/3] docker compose up -d ...
docker compose up -d
if %errorlevel% neq 0 (
    echo [ERROR] compose up failed. Check: docker compose ps
    pause
    exit /b 1
)

echo [2/3] Waiting backend healthy (Neon)...
set TRIES=0
:waitloop
for /f %%s in ('docker inspect ghassanstore_backend --format "{{.State.Health.Status}}" 2^>nul') do set H=%%s
if "%H%"=="healthy" goto healthy
set /a TRIES+=1
if %TRIES% GEQ 30 (
    echo [ERROR] backend ma-healthy-ch. Check: docker logs ghassanstore_backend
    pause
    exit /b 1
)
timeout /t 5 /nobreak >nul
goto waitloop
:healthy
echo [OK] backend healthy

rem --- report which tunnels are actually up -------------------------------
set "UP_PRIMARY=down"
set "UP_FALLBACK=down"
for /f %%c in ('curl.exe -s -o NUL -w "%%{http_code}" --max-time 20 https://%PRIMARY_DOMAIN%%HEALTH_PATH%') do set C1=%%c
if "%C1%"=="200" set "UP_PRIMARY=UP"
for /f %%c in ('curl.exe -s -o NUL -w "%%{http_code}" --max-time 20 https://%FALLBACK_DOMAIN%%HEALTH_PATH%') do set C2=%%c
if "%C2%"=="200" set "UP_FALLBACK=UP"

echo [3/3] Tunnels: cloudflare=%UP_PRIMARY%  ngrok=%UP_FALLBACK%

if "%UP_FALLBACK%"=="down" (
    echo.
    echo   ngrok fallback is down. Starting it on its own reserved domain...
    tasklist /FI "IMAGENAME eq ngrok.exe" 2>NUL | find /I "ngrok.exe" >NUL
    if %errorlevel%==0 (
        echo   [OK] ngrok deja khdam
    ) else (
        if defined NGROK_AUTHTOKEN (
            start "GhassanStore ngrok FALLBACK" /MIN "%NGROK_BIN%" http --authtoken=%NGROK_AUTHTOKEN% --url=%FALLBACK_DOMAIN% --log="%~dp0logs\ngrok.log" --log-level=info 8088
        ) else if exist "%USERPROFILE%\ngrok\ngrok.yml" (
            start "GhassanStore ngrok FALLBACK" /MIN "%NGROK_BIN%" http --url=%FALLBACK_DOMAIN% --log="%~dp0logs\ngrok.log" --log-level=info 8088
        ) else (
            echo   [SKIP] No ngrok credentials found. Either:
            echo          ngrok config add-authtoken ^<token^>   (writes %%USERPROFILE%%\ngrok\ngrok.yml)
            echo          or set NGROK_AUTHTOKEN in the environment.
            echo          Cloudflare is the primary tunnel, so this is optional.
        )
    )
)

echo.
echo  ===============================================
if "%UP_PRIMARY%"=="UP" (
    echo   PRIMARY  : https://%PRIMARY_DOMAIN%
) else (
    echo   PRIMARY  : https://%PRIMARY_DOMAIN%  ^(NOT UP - tunnel token missing or domain has no DNS yet^)
)
echo   FALLBACK : https://%FALLBACK_DOMAIN%
echo.
echo   Build the app against whichever is UP:
echo     primary : -PRELEASE_BASE_URL=https://%PRIMARY_DOMAIN%/
echo     fallback: -PRELEASE_BASE_URL=https://%FALLBACK_DOMAIN%/
echo  ===============================================
echo.
pause