@echo off
setlocal
set "JAVA=%JAVA_HOME%\bin\java.exe"
if exist "%USERPROFILE%\.jdks\openjdk-25.0.2\bin\java.exe" set "JAVA=%USERPROFILE%\.jdks\openjdk-25.0.2\bin\java.exe"
if not exist "%JAVA%" set "JAVA=java"
set "ENGINE=%~dp0engine\target\novadb-engine-0.1.0-SNAPSHOT.jar"
if not exist "%ENGINE%" (
    echo Run verify.ps1 first.
    exit /b 1
)
if "%~1"=="" (
    "%JAVA%" -cp "%ENGINE%" dev.novadb.cli.Shell "%~dp0sandbox.nova"
) else (
    "%JAVA%" -cp "%ENGINE%" dev.novadb.cli.Shell "%~1"
)
exit /b %errorlevel%
