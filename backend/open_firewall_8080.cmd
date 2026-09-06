@echo off
:: P0 FIX: previous version opened 8080 (raw backend, NO nginx rate-limits) to the
:: WORLD (profile=any) — any run bypassed login 5r/s + ai 2r/s guards.
:: Now: 8080 is LOCALHOST-ONLY (127.0.0.1); only the nginx edge (8088) may be
:: exposed, and ONLY on private/domain profiles — never `profile=any`.
:: Right-click -> Run as administrator
netsh advfirewall firewall delete rule name="GhassanStore-8080" >nul 2>&1
netsh advfirewall firewall add rule name="GhassanStore-8080-localhost" dir=in action=allow protocol=TCP localport=8080 remoteip=127.0.0.1 profile=any
netsh advfirewall firewall delete rule name="GhassanStore-80" >nul 2>&1
netsh advfirewall firewall delete rule name="GhassanStore-443" >nul 2>&1
echo.
echo Done. 8080 is now localhost-only. Expose ONLY the nginx edge (8088) intentionally:
echo   netsh advfirewall firewall show rule name="GhassanStore-8080-localhost"
pause
