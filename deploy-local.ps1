<#
.SYNOPSIS
    Kuleana Systems - Local Docker Deployment Script (PowerShell)
.DESCRIPTION
    Builds and deploys all 5 Kuleana Systems backend services and all 4 frontend UIs
    via Docker Compose.
.EXAMPLE
    .\deploy-local.ps1            # Full build & deploy
    .\deploy-local.ps1 -NoBuild   # Spin up without recompiling Gradle JARs
    .\deploy-local.ps1 -LocalDb   # Include local PostgreSQL profile
    .\deploy-local.ps1 -Down      # Stop and remove containers
    .\deploy-local.ps1 -Logs      # Stream container logs
    .\deploy-local.ps1 -Status    # Check health status across all services
#>
[CmdletBinding()]
param (
    [switch]$Down,
    [switch]$Stop,
    [switch]$Logs,
    [switch]$Status,
    [switch]$NoBuild,
    [switch]$LocalDb
)

$ErrorActionPreference = "Stop"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $ScriptDir

$ComposeFile = Join-Path $ScriptDir "docker-compose.yml"
$EnvFile = Join-Path $ScriptDir ".env"

if (-not (Test-Path $EnvFile)) {
    Write-Warning "[Kuleana] .env file not found at $EnvFile. Copy .env.example to .env and configure required secrets."
}

# Auto-load .env into environment
if (Test-Path $EnvFile) {
    Get-Content $EnvFile | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith("#") -and $line.Contains("=")) {
            $parts = $line.Split("=", 2)
            $k = $parts[0].Trim()
            $v = $parts[1].Trim()
            [System.Environment]::SetEnvironmentVariable($k, $v, "Process")
        }
    }
}

$ComposeArgs = @("-f", $ComposeFile)
if ($LocalDb) {
    $ComposeArgs += @("--profile", "local-db")
}

# --- TEARDOWN ---
if ($Down -or $Stop) {
    Write-Host "`n[Kuleana] Stopping and removing containers..." -ForegroundColor Yellow
    docker compose @ComposeArgs down
    Write-Host "[Kuleana] All local containers stopped.`n" -ForegroundColor Green
    exit 0
}

# --- LOGS ---
if ($Logs) {
    Write-Host "`n[Kuleana] Streaming container logs (Ctrl+C to exit)..." -ForegroundColor Cyan
    docker compose @ComposeArgs logs -f
    exit 0
}

# --- STATUS ---
if ($Status) {
    Write-Host "`n=== Kuleana Local Docker Status ===" -ForegroundColor Cyan
    docker compose @ComposeArgs ps
    Write-Host "`nChecking backend health endpoints..." -ForegroundColor Gray

    $Backends = @(
        @{ Name = "auth-service";     Port = 8081 },
        @{ Name = "assets-service";   Port = 8082 },
        @{ Name = "tracker-service";  Port = 8083 },
        @{ Name = "intake-service";   Port = 8084 },
        @{ Name = "ringside-service"; Port = 8085 }
    )
    foreach ($svc in $Backends) {
        try {
            $health = Invoke-RestMethod -Uri "http://localhost:$($svc.Port)/actuator/health" -TimeoutSec 4 -ErrorAction Stop
            Write-Host ("  {0,-18} ({1}): UP ({2})" -f $svc.Name, $svc.Port, $health.status) -ForegroundColor Green
        } catch {
            Write-Host ("  {0,-18} ({1}): OFFLINE / STARTING" -f $svc.Name, $svc.Port) -ForegroundColor Yellow
        }
    }

    Write-Host "`nChecking frontend UI endpoints..." -ForegroundColor Gray
    $Frontends = @(
        @{ Name = "kule-admin UI";   Port = 3000 },
        @{ Name = "kule-assets UI";  Port = 3001 },
        @{ Name = "kule-tracker UI"; Port = 3002 },
        @{ Name = "intake UI";       Port = 3003 },
        @{ Name = "ringside UI";     Port = 3004 }
    )
    foreach ($ui in $Frontends) {
        try {
            $res = Invoke-WebRequest -Uri "http://localhost:$($ui.Port)" -TimeoutSec 3 -UseBasicParsing -ErrorAction Stop
            Write-Host ("  {0,-18} ({1}): UP (HTTP {2})" -f $ui.Name, $ui.Port, $res.StatusCode) -ForegroundColor Green
        } catch {
            Write-Host ("  {0,-18} ({1}): OFFLINE / STARTING" -f $ui.Name, $ui.Port) -ForegroundColor Yellow
        }
    }
    Write-Host ""
    exit 0
}

# --- BUILD & DEPLOY ---
Write-Host "`n===============================================" -ForegroundColor Cyan
Write-Host "   Kuleana Systems - Local Docker Deployer    " -ForegroundColor Cyan
Write-Host "===============================================`n" -ForegroundColor Cyan

if (-not $NoBuild) {
    Write-Host "[1/2] Building all 5 Backend Executable JARs (Java 25)..." -ForegroundColor Yellow
    & ".\gradlew.bat" `
        :services:auth-service:bootJar `
        :services:assets-service:bootJar `
        :services:tracker-service:bootJar `
        :services:intake-service:bootJar `
        :services:ringside-service:bootJar `
        -x test
    if ($LASTEXITCODE -ne 0) {
        Write-Error "[Kuleana] Backend build failed! Aborting deployment."
        exit 1
    }
    Write-Host "       Backend JARs built successfully." -ForegroundColor Green
}

Write-Host "`n[2/2] Building and starting Docker containers (frontend apps build in multi-stage Docker)..." -ForegroundColor Yellow
docker compose @ComposeArgs up -d --build
if ($LASTEXITCODE -ne 0) {
    Write-Error "[Kuleana] Docker Compose startup failed!"
    exit 1
}

Write-Host "`n===============================================" -ForegroundColor Green
Write-Host "   Deployment Complete! All services running.  " -ForegroundColor Green
Write-Host "===============================================" -ForegroundColor Green
Write-Host "  - Kuleana Admin UI:      http://localhost:3000" -ForegroundColor Cyan
Write-Host "  - Kuleana Assets UI:     http://localhost:3001" -ForegroundColor Cyan
Write-Host "  - Kuleana Tracker UI:    http://localhost:3002" -ForegroundColor Cyan
Write-Host "  - Kuleana Intake UI:     http://localhost:3003" -ForegroundColor Cyan
Write-Host "  - Ringside UI:           http://localhost:3004" -ForegroundColor Cyan
Write-Host "  - Auth Service API:      http://localhost:8081" -ForegroundColor Cyan
Write-Host "  - Assets Service API:    http://localhost:8082" -ForegroundColor Cyan
Write-Host "  - Tracker Service API:   http://localhost:8083" -ForegroundColor Cyan
Write-Host "  - Intake Service API:    http://localhost:8084" -ForegroundColor Cyan
Write-Host "  - Ringside Service API:  http://localhost:8085" -ForegroundColor Cyan
Write-Host "`nCommands:" -ForegroundColor Gray
Write-Host "  .\deploy-local.ps1 -Logs    # View live logs"
Write-Host "  .\deploy-local.ps1 -Status  # Health checks"
Write-Host "  .\deploy-local.ps1 -Down    # Stop all containers`n"
