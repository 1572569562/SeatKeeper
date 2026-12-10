@echo off
setlocal
set "SCRIPT_DIR=%~dp0"
if not defined JAVA_HOME (
  echo [ERROR] 请先把 JAVA_HOME 指向 JDK17 目录
  exit /b 1
)
"%JAVA_HOME%\bin\java.exe" -jar "%SCRIPT_DIR%target\seatkeeper-guardian.jar" %*
exit /b %ERRORLEVEL%
