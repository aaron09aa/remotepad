@echo off
chcp 65001 >nul
cd /d "%~dp0"
if exist "runtime\python.exe" (
  "runtime\python.exe" -u receiver.py
  pause
  exit /b
)
where py >nul 2>&1
if %errorlevel%==0 (
  py -3 receiver.py
) else (
  python receiver.py
)
if errorlevel 1 echo Instala Python 3 desde python.org y habilita PATH.
pause
