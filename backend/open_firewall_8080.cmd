@echo off
:: Right-click -> Run as administrator
netsh advfirewall firewall add rule name="GhassanStore-8080" dir=in action=allow protocol=TCP localport=8080 profile=any
netsh advfirewall firewall add rule name="GhassanStore-80"   dir=in action=allow protocol=TCP localport=80   profile=any
netsh advfirewall firewall add rule name="GhassanStore-443"  dir=in action=allow protocol=TCP localport=443  profile=any
echo.
echo Done. Verify with:
echo   netsh advfirewall firewall show rule name="GhassanStore-8080"
pause
