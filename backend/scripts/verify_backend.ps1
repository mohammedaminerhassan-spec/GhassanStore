param(
    [int]$ReadyTimeoutSec = 90,
    [switch]$NoDeploy
)

$ErrorActionPreference = 'Stop'
$backendDir = Split-Path -Parent $PSScriptRoot
Push-Location $backendDir

try {
    Write-Host "=== 1/4 build (compiler is the only authority) ==="
    $build = docker compose build backend 2>&1
    $build | Out-String | Write-Host
    $errs = @($build | Select-String -Pattern ': error:|error: ' -CaseSensitive:$false)
    $warns = @($build | Select-String -Pattern ': warning:' -CaseSensitive:$false)
    Write-Host ("errors={0} warnings={1}" -f $errs.Count, $warns.Count)
    if ($errs.Count -gt 0) {
        $errs | Select-Object -First 40 | ForEach-Object { Write-Host $_.Line }
        throw "BUILD FAILED"
    }

    if (-not $NoDeploy) {
        Write-Host "=== 2/4 deploy ==="
        docker compose up -d backend 2>&1 | Out-String | Write-Host
    }

    Write-Host ("=== 3/4 waiting for readiness (max {0}s) ===" -f $ReadyTimeoutSec)
    $deadline = (Get-Date).AddSeconds($ReadyTimeoutSec)
    $ok = $false
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 3
        try {
            $r = Invoke-WebRequest -Uri "http://127.0.0.1:8088/api/v1/health/ready" -UseBasicParsing -TimeoutSec 5
            Write-Host ("ready: {0} {1}" -f $r.StatusCode, $r.Content)
            $ok = $true
            break
        } catch {
            Write-Host "  not ready yet..."
        }
    }
    if (-not $ok) { throw "BACKEND DID NOT BECOME READY" }

    Write-Host "=== 4/4 startup diagnostics ==="
    docker logs ghassanstore_backend 2>&1 | Select-String -Pattern "WorkerPools|DB client|statement_timeout|LOG_LEVEL|Loaded|listening|FATAL|ERROR" |
        Select-Object -Last 25 | ForEach-Object { Write-Host $_.Line }

    $fatal = @(docker logs ghassanstore_backend 2>&1 | Select-String -Pattern "FATAL")
    if ($fatal.Count -gt 0) { throw "FATAL lines present in the log" }

    Write-Host ""
    Write-Host "VERIFY: OK - compiled clean, backend ready."
}
finally {
    Pop-Location
}
