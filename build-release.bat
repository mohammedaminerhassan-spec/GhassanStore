@echo off
cd /d "%~dp0"
set SP=
set KP=
for /f "tokens=1,* delims==" %%a in (local.properties) do (
  if "%%a"=="STORE_PASSWORD" set SP=%%b
  if "%%a"=="KEY_PASSWORD" set KP=%%b
)
call gradlew.bat assembleRelease -PSTORE_PASSWORD=%SP% -PKEY_PASSWORD=%KP%
call gradlew.bat --stop
echo.
echo DONE — APK: app\build\outputs\apk\release\app-release.apk
echo Daemons stopped — no 4GB left behind.
pause
