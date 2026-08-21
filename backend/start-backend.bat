@echo off
title GhassanStore Backend
color 0A

echo.
echo  =====================================
echo   GhassanStore Backend - PC Local
echo   Database: Neon Cloud (PostgreSQL)
echo   Port: 8080
echo  =====================================
echo.

REM Check Docker is running
docker info >nul 2>&1
if %errorlevel% neq 0 (
    echo [ERROR] Docker mashi khdam! Webdi Docker Desktop awwel.
    pause
    exit /b 1
)

echo [1/3] Webbing backend (docker-compose up --build)...
echo.
docker-compose up --build

echo.
echo Backend wqef.
pause
