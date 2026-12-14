@echo off
title Nail Studio Server
echo Starting Nail Studio on http://localhost:8080 ...

set "JAR_PATH=%~dp0demo-0.0.1-SNAPSHOT.jar"
if not exist "%JAR_PATH%" set "JAR_PATH=%~dp0target\demo-0.0.1-SNAPSHOT.jar"

if not exist "%JAR_PATH%" (
    echo ERROR: Could not find demo-0.0.1-SNAPSHOT.jar
    pause
    exit /b 1
)

:: Start Spring Boot using javaw (windowless) so it keeps running after this window closes
start "" javaw -jar "%JAR_PATH%" --server.address=0.0.0.0 --server.port=8080 --app.security.require-https=false --app.local-dashboard-only=true --spring.datasource.url=jdbc:postgresql://localhost:5432/mydb --spring.datasource.username=myuser --spring.datasource.password=mypassword

:: Wait until port 8080 is listening, open Chrome, then auto-close this command window
powershell -NoProfile -Command "$ready=$false; for ($i=0; $i -lt 45; $i++) { try { $c = New-Object System.Net.Sockets.TcpClient('127.0.0.1', 8080); $c.Close(); $ready=$true; break } catch { Start-Sleep -Seconds 1 } }; if ($ready) { try { Start-Process 'chrome' 'http://localhost:8080' } catch { Start-Process 'http://localhost:8080' }; exit 0 } else { Write-Host 'Server failed to start within 45 seconds.' -ForegroundColor Red; exit 1 }"

if errorlevel 1 pause
