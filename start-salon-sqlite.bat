@echo off
title Nail Studio Server (Standalone SQLite)
echo Starting Nail Studio (SQLite) on http://localhost:8080 ...

set "JAR_PATH=%~dp0demo-0.0.1-SNAPSHOT.jar"
if not exist "%JAR_PATH%" set "JAR_PATH=%~dp0target\demo-0.0.1-SNAPSHOT.jar"

if not exist "%JAR_PATH%" (
    echo ERROR: Could not find demo-0.0.1-SNAPSHOT.jar
    pause
    exit /b 1
)

:: Start Spring Boot using standalone SQLite profile (creates salon-data.db next to the JAR - no PostgreSQL needed)
start "" javaw -jar "%JAR_PATH%" --spring.profiles.active=sqlite

:: Wait until port 8080 is listening, open Chrome, then auto-close this command window
powershell -NoProfile -Command "$ready=$false; for ($i=0; $i -lt 45; $i++) { try { $c = New-Object System.Net.Sockets.TcpClient('127.0.0.1', 8080); $c.Close(); $ready=$true; break } catch { Start-Sleep -Seconds 1 } }; if ($ready) { try { Start-Process 'chrome' 'http://localhost:8080' } catch { Start-Process 'http://localhost:8080' }; exit 0 } else { Write-Host 'Server failed to start within 45 seconds.' -ForegroundColor Red; exit 1 }"

if errorlevel 1 pause
