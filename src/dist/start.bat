@echo off
rem Start MyBatis SQL Search. It opens the search page in your browser.
rem Requires Java 17 or later. It looks in JAVA_HOME first, then in the folders on PATH,
rem and uses the first Java whose version is 17 or later.
rem Usage: start.bat [folder]   (the folder is loaded right after start)
setlocal
set "JAR=%~dp0mybatis-sql-search.jar"
set "JAVA_DIR="
if defined JAVA_HOME call :pick "%JAVA_HOME%\bin"
if not defined JAVA_DIR for /f "delims=" %%P in ('where java.exe 2^>nul') do call :pick "%%~dpP."
if not defined JAVA_DIR (
  echo Java 17 or later was not found.
  echo Install Java 17 or later, or set JAVA_HOME to the folder where it is installed.
  pause
  exit /b 1
)
start "" "%JAVA_DIR%\javaw.exe" -jar "%JAR%" %*
exit /b 0

rem Use the folder %1 if it has java.exe and javaw.exe of version 17 or later.
:pick
if defined JAVA_DIR exit /b 0
if not exist "%~1\java.exe" exit /b 0
if not exist "%~1\javaw.exe" exit /b 0
set "VERFILE=%TEMP%\mybatis-sql-search-java-%RANDOM%.txt"
"%~1\java.exe" -XshowSettings:properties -version 2> "%VERFILE%"
set "VER="
for /f "tokens=2 delims==" %%V in ('findstr /c:"java.specification.version" "%VERFILE%"') do set "VER=%%V"
del "%VERFILE%" 2>nul
if not defined VER exit /b 0
set "VER=%VER: =%"
for /f "tokens=1 delims=." %%A in ("%VER%") do set "MAJOR=%%A"
if "%MAJOR%"=="1" exit /b 0
if %MAJOR% GEQ 17 set "JAVA_DIR=%~1"
exit /b 0
