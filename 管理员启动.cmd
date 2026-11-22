@echo off
cd /d "%~dp0"
echo Starting kwifi as administrator...
echo Click YES on the UAC window that appears.
powershell -NoProfile -Command "Start-Process -FilePath '%~dp0kwifi.exe' -Verb RunAs"
echo.
echo If kwifi is already running as administrator, just close this window.
timeout /t 3 >nul
