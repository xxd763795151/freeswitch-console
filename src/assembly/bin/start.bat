@echo off
setlocal EnableExtensions EnableDelayedExpansion
chcp 65001 >nul

for %%I in ("%~dp0..") do set "APP_HOME=%%~fI"

if defined JAVA_HOME (
    set "JAVA_CMD=%JAVA_HOME%\bin\java.exe"
    if not exist "!JAVA_CMD!" (
        echo [ERROR] JAVA_HOME is set to "!JAVA_HOME!", but "!JAVA_CMD!" was not found.
        set "EXIT_CODE=1"
        goto :fail
    )
) else (
    where java >nul 2>&1
    if errorlevel 1 (
        echo [ERROR] Java 21+ is required, but "java" was not found on PATH and JAVA_HOME is not set.
        set "EXIT_CODE=1"
        goto :fail
    )
    set "JAVA_CMD=java"
)

set "JAVA_VERSION="
set "JAVA_MAJOR="
for /f "tokens=1,2,3 delims= " %%A in ('""!JAVA_CMD!" -version 2>&1"') do (
    if /i "%%~B"=="version" if not defined JAVA_VERSION (
        set "JAVA_VERSION=%%~C"
        for /f "tokens=1 delims=.-_+" %%V in ("%%~C") do set "JAVA_MAJOR=%%V"
    )
)

if not defined JAVA_MAJOR (
    echo [ERROR] Unable to determine Java version from "!JAVA_CMD!". Java 21+ is required.
    set "EXIT_CODE=1"
    goto :fail
)

set /a JAVA_MAJOR_NUM=JAVA_MAJOR 2>nul
if not "!JAVA_MAJOR_NUM!"=="!JAVA_MAJOR!" (
    echo [ERROR] Unexpected Java version "!JAVA_VERSION!" from "!JAVA_CMD!". Java 21+ is required.
    set "EXIT_CODE=1"
    goto :fail
)

if !JAVA_MAJOR_NUM! lss 21 (
    echo [ERROR] Java 21+ is required, but found version "!JAVA_VERSION!" at "!JAVA_CMD!".
    set "EXIT_CODE=1"
    goto :fail
)

set "JAR_FILE="
set /a JAR_COUNT=0
for %%F in ("%APP_HOME%\lib\freeswitch-console-*.jar") do (
    set "JAR_FILE=%%~fF"
    set /a JAR_COUNT+=1
)

if !JAR_COUNT! equ 0 (
    echo [ERROR] No JAR matching "%APP_HOME%\lib\freeswitch-console-*.jar" was found.
    set "EXIT_CODE=1"
    goto :fail
)
if !JAR_COUNT! gtr 1 (
    echo [ERROR] Multiple JARs matched "%APP_HOME%\lib\freeswitch-console-*.jar". Keep only one release JAR in lib\.
    set "EXIT_CODE=1"
    goto :fail
)

if not defined JAVA_OPTS (
    set "JAVA_OPTS=-Xms256m -Xmx512m -Dfile.encoding=UTF-8"
)

echo [INFO] Starting FreeSWITCH Console...
echo [INFO] APP_HOME : %APP_HOME%
echo [INFO] JAVA_CMD : !JAVA_CMD! (version !JAVA_VERSION!)
echo [INFO] JAR_FILE : !JAR_FILE!

pushd "%APP_HOME%"
"!JAVA_CMD!" %JAVA_OPTS% -jar "!JAR_FILE!" %*
set "EXIT_CODE=%ERRORLEVEL%"
popd

if %EXIT_CODE% neq 0 goto :fail
exit /b 0

:fail
echo %CMDCMDLINE% | find /i "/c" >nul
if not errorlevel 1 pause
exit /b %EXIT_CODE%
