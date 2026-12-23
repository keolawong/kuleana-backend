<#
.SYNOPSIS
    Kuleana Systems - Local Docker Deployment Script (PowerShell)
.DESCRIPTION
    Builds and deploys Wave 1 Kuleana Systems services (auth-service, tracker-service,
    kule-admin, kule-tracker, and the single-origin local Nginx gateway) via Docker Compose.
    Wave 2+ services (assets, intake, ringside) are shelved behind --profile shelved.
.EXAMPLE
    .\deploy-local.ps1                  # Wave 1 build & deploy
    .\deploy-local.ps1 -NoBuild         # Spin up without recompiling Gradle JARs
    .\deploy-local.ps1 -LocalDb         # Include local PostgreSQL profile
    .\deploy-local.ps1 -IncludeShelved  # Include shelved Wave 2+ services
    .\deploy-local.ps1 -Down            # Stop and remove containers
    .\deploy-local.ps1 -Logs            # Stream container logs
    .\deploy-local.ps1 -Status          # Check health status across active services
#>
[CmdletBinding()]
param (
    [switch]$Down,
    [switch]$Stop,
    [switch]$Logs,
    [switch]$Status,
    [switch]$NoBuild,
    [switch]$LocalDb,
    [switch]$IncludeShelved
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
if ($IncludeShelved) {
    $ComposeArgs += @("--profile", "shelved")
}

# --- TEARDOWN ---
if ($Down -or $Stop) {
    Write-Host "`n[Kuleana] Stopping and removing containers..." -ForegroundColor Yellow
    docker compose -f $ComposeFile --profile local-db --profile shelved down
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
    Write-Host "`n=== Kuleana Local Docker Status (Wave 1 Active) ===" -ForegroundColor Cyan
    docker compose @ComposeArgs ps
    Write-Host "`nChecking backend health endpoints..." -ForegroundColor Gray

    $Backends = @(
        @{ Name = "auth-service";     Port = 8081 },
        @{ Name = "tracker-service";  Port = 8082 }
    )
    if ($IncludeShelved) {
        $Backends += @(
            @{ Name = "assets-service";   Port = 8083 },
            @{ Name = "intake-service";   Port = 8084 },
            @{ Name = "ringside-service"; Port = 8085 }
        )
    }
    foreach ($svc in $Backends) {
        try {
            $health = Invoke-RestMethod -Uri "http://localhost:$($svc.Port)/actuator/health" -TimeoutSec 4 -ErrorAction Stop
            Write-Host ("  {0,-18} ({1}): UP ({2})" -f $svc.Name, $svc.Port, $health.status) -ForegroundColor Green
        } catch {
            Write-Host ("  {0,-18} ({1}): OFFLINE / STARTING" -f $svc.Name, $svc.Port) -ForegroundColor Yellow
        }
    }

    Write-Host "`nChecking gateway & frontend UI endpoints..." -ForegroundColor Gray
    $Frontends = @(
        @{ Name = "local gateway";   Port = 8080; Path = "/access/" },
        @{ Name = "kule-admin UI";   Port = 3000; Path = "/" },
        @{ Name = "kule-tracker UI"; Port = 3001; Path = "/" }
    )
    if ($IncludeShelved) {
        $Frontends += @(
            @{ Name = "kule-assets UI"; Port = 3002; Path = "/" },
            @{ Name = "intake UI";      Port = 3003; Path = "/" },
            @{ Name = "ringside UI";    Port = 3004; Path = "/" }
        )
    }
    foreach ($ui in $Frontends) {
        try {
            $res = Invoke-WebRequest -Uri "http://localhost:$($ui.Port)$($ui.Path)" -TimeoutSec 3 -UseBasicParsing -ErrorAction Stop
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
    $GradleTasks = @(
        ":services:auth-service:bootJar",
        ":services:tracker-service:bootJar"
    )
    if ($IncludeShelved) {
        $GradleTasks += @(
            ":services:assets-service:bootJar",
            ":services:intake-service:bootJar",
            ":services:ringside-service:bootJar"
        )
        Write-Host "[1/2] Building all 5 Backend Executable JARs (Wave 1 + Shelved, Java 25)..." -ForegroundColor Yellow
    } else {
        Write-Host "[1/2] Building Wave 1 Backend Executable JARs (auth-service, tracker-service, Java 25)..." -ForegroundColor Yellow
    }
    & ".\gradlew.bat" @GradleTasks -x test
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
Write-Host "   Deployment Complete! Wave 1 services up.   " -ForegroundColor Green
Write-Host "===============================================" -ForegroundColor Green
Write-Host "  - Local Gateway (Access):  http://localhost:8080/access" -ForegroundColor Cyan
Write-Host "  - Local Gateway (Tracker): http://localhost:8080/tracker" -ForegroundColor Cyan
Write-Host "  - Kuleana Admin UI:        http://localhost:3000" -ForegroundColor Cyan
Write-Host "  - Kuleana Tracker UI:      http://localhost:3001" -ForegroundColor Cyan
Write-Host "  - Auth Service API:        http://localhost:8081" -ForegroundColor Cyan
Write-Host "  - Tracker Service API:     http://localhost:8082" -ForegroundColor Cyan
if ($IncludeShelved) {
    Write-Host "  - [Shelved] Assets UI:     http://localhost:3002" -ForegroundColor DarkCyan
    Write-Host "  - [Shelved] Intake UI:     http://localhost:3003" -ForegroundColor DarkCyan
    Write-Host "  - [Shelved] Ringside UI:   http://localhost:3004" -ForegroundColor DarkCyan
    Write-Host "  - [Shelved] Assets API:    http://localhost:8083" -ForegroundColor DarkCyan
    Write-Host "  - [Shelved] Intake API:    http://localhost:8084" -ForegroundColor DarkCyan
    Write-Host "  - [Shelved] Ringside API:  http://localhost:8085" -ForegroundColor DarkCyan
}
Write-Host "`nCommands:" -ForegroundColor Gray
Write-Host "  .\deploy-local.ps1 -Logs            # View live logs"
Write-Host "  .\deploy-local.ps1 -Status          # Health checks"
Write-Host "  .\deploy-local.ps1 -IncludeShelved  # Also start shelved Wave 2+ services"
Write-Host "  .\deploy-local.ps1 -Down            # Stop all containers`n"
