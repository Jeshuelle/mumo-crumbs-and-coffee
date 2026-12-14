@echo off
title Mumo - Crumbs and Coffee Server
cd /d "%~dp0"

echo ============================================
echo   Mumo - Crumbs and Coffee
echo ============================================
echo.

where javac >nul 2>nul
if errorlevel 1 (
  echo ERROR: Java JDK was not found. Please install JDK 21 or newer.
  echo.
  pause
  exit /b 1
)

if not exist "config.properties" (
  echo WARNING: config.properties was not found in this folder.
  echo Copy config.example.properties to config.properties and enter your MySQL password.
  echo.
)

set JAR=
for %%f in (lib\mysql-connector*.jar) do set JAR=%%f
if "%JAR%"=="" (
  echo ERROR: The MySQL connector jar was not found in the lib folder.
  echo.
  pause
  exit /b 1
)

echo Compiling...
if not exist "bin" mkdir "bin"
javac -encoding UTF-8 -cp "%JAR%" -d bin src\MumoServer.java
if errorlevel 1 (
  echo.
  echo ERROR: The code could not be compiled. Read the messages above.
  echo.
  pause
  exit /b 1
)

echo.
echo Starting the server...
echo Open http://localhost:8080 in your browser.
echo Keep this window open while using the system. Close it or press Ctrl+C to stop.
echo.
start "" "http://localhost:8080"
java -cp "bin;%JAR%" MumoServer

echo.
echo The server has stopped.
pause
