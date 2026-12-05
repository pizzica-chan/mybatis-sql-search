@echo off
rem Build the executable jar and put it in target\dist with start.bat, cli.bat and stop.bat.
rem Requires Maven and JDK 17 or later. It looks in JAVA_HOME first, then in the folders on PATH,
rem and builds with the first JDK (with javac) whose version is 17 or later.
setlocal
cd /d "%~dp0"

set "JDK_BIN="
if defined JAVA_HOME call :pick "%JAVA_HOME%\bin"
if not defined JDK_BIN for /f "delims=" %%P in ('where java.exe 2^>nul') do call :pick "%%~dpP."
if not defined JDK_BIN (
  echo JDK 17 or later was not found.
  echo Install JDK 17 or later, or set JAVA_HOME to the folder where it is installed.
  exit /b 1
)
rem Maven runs the compiler and the tests with the JDK in JAVA_HOME.
for %%D in ("%JDK_BIN%\..") do set "JAVA_HOME=%%~fD"
echo Building with %JAVA_HOME%

rem The running app locks target\dist\mybatis-sql-search.jar, and "mvn clean" fails on it.
rem Build the jar first without cleaning, and quit the app with it (--stop), whatever version target\dist has.
if exist target\dist\mybatis-sql-search.jar (
  call mvn -q package -DskipTests || exit /b 1
  "%JAVA_HOME%\bin\java.exe" -jar target\mybatis-sql-search.jar --stop || exit /b 1
)

call mvn -q clean package || exit /b 1

if exist target\dist rmdir /s /q target\dist
mkdir target\dist
copy /y target\mybatis-sql-search.jar target\dist\ >nul || exit /b 1
copy /y src\dist\start.bat target\dist\ >nul || exit /b 1
copy /y src\dist\cli.bat target\dist\ >nul || exit /b 1
copy /y src\dist\stop.bat target\dist\ >nul || exit /b 1

echo.
echo Done: target\dist
echo   start.bat  opens the search page in your browser
echo   cli.bat    searches from the command line
echo   stop.bat   quits the running app
exit /b 0

rem Use the folder %1 if it has java.exe and javac.exe of version 17 or later.
:pick
if defined JDK_BIN exit /b 0
if not exist "%~1\java.exe" exit /b 0
if not exist "%~1\javac.exe" exit /b 0
set "VERFILE=%TEMP%\mybatis-sql-search-java-%RANDOM%.txt"
"%~1\java.exe" -XshowSettings:properties -version 2> "%VERFILE%"
set "VER="
for /f "tokens=2 delims==" %%V in ('findstr /c:"java.specification.version" "%VERFILE%"') do set "VER=%%V"
del "%VERFILE%" 2>nul
if not defined VER exit /b 0
set "VER=%VER: =%"
for /f "tokens=1 delims=." %%A in ("%VER%") do set "MAJOR=%%A"
if "%MAJOR%"=="1" exit /b 0
if %MAJOR% GEQ 17 set "JDK_BIN=%~1"
exit /b 0
