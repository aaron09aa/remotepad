@echo off
setlocal
cd /d "%~dp0"
if exist "C:\Program Files\Java\jdk-17\bin\java.exe" set "JAVA_HOME=C:\Program Files\Java\jdk-17"
call gradlew.bat assembleDebug lintDebug
exit /b %errorlevel%
