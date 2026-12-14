@echo off
cd /d "%~dp0"
echo.
echo   Starting the local server for the piano coach...
echo   A browser window will open in a second.
echo.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0server.ps1"
echo.
echo   Server stopped.
pause
