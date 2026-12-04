@echo off
rem Compila la app y corre las pruebas unitarias. Resultado en tools\build_log.txt
cd /d "%~dp0.."
set "JAVA_HOME="
for /d %%D in ("%USERPROFILE%\.jdks\temurin-21*") do set "JAVA_HOME=%%D"
if not defined JAVA_HOME if exist "C:\Program Files\Android\Android Studio\jbr" set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
echo JAVA_HOME=%JAVA_HOME%> tools\build_log.txt
echo INICIO %DATE% %TIME%>> tools\build_log.txt
call gradlew.bat testDebugUnitTest assembleDebug --console=plain >> tools\build_log.txt 2>&1
echo EXIT=%ERRORLEVEL%>> tools\build_log.txt
echo FIN %DATE% %TIME%>> tools\build_log.txt
