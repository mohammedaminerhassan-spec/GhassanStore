@echo off
echo Starting cloudflared tunnel...
cd /d C:\Users\Ghassan PC\Documents\Ghassanstore\backend
cloudflared.exe tunnel --loglevel info --url http://localhost:8080 > cloudflared_log.txt 2>&1 &
echo Tunnel started
