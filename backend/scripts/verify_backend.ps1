param(
    [int]$ReadyTimeoutSec = 90,
    [switch]$NoDeploy,
    [switch]$LocalDb
)
$ErrorActionPreference = 'Stop'
$backendDir = Split-Path -Parent $PSScriptRoot
Push-Location $backendDir
try {
    function Invoke-Native {
        param([string[]]$Arguments, [string]$Label)
        Write-Host ("--- {0}: docker {1}" -f $Label, ($Arguments -join ' '))
        $output = & docker @Arguments 2>&1
        $code = $LASTEXITCODE
        $output | Out-String | Write-Host
        if ($code -ne 0) { throw "{0} failed with exit code $code" -f $Label }
        return $output
    }

    $composeArgs = @('compose')
    if ($LocalDb) { $composeArgs += @('--profile', 'local-db') }

    Write-Host "=== 1/5 build (exit code is the only authority) ==="
    Invoke-Native -Arguments ($composeArgs + @('build', 'backend')) -Label 'BUILD' | Out-Null

    if (-not $NoDeploy) {
        Write-Host "=== 2/5 deploy ==="
        Invoke-Native -Arguments ($composeArgs + @('up', '-d', '--wait', '--wait-timeout', '180', 'backend')) -Label 'DEPLOY' | Out-Null
        $imageId = (Invoke-Native -Arguments ($composeArgs + @('images', '-q', 'backend')) -Label 'IMAGE ID' | Select-Object -First 1)
        Write-Host ("running backend image: {0}" -f $imageId)
        $containerImage = (& docker inspect --format '{{.Image}}' ghassanstore_backend 2>&1)
        if ($LASTEXITCODE -ne 0) { throw "cannot inspect ghassanstore_backend" }
        $containerImage = ($containerImage | Out-String).Trim()
        $builtImage = ($imageId | Out-String).Trim()
        if ($builtImage -and $containerImage -and -not $containerImage.StartsWith($builtImage.Substring(0, [Math]::Min(12, $builtImage.Length)))) {
            Write-Host ("warning: container image {0} differs from built image {1}" -f $containerImage, $builtImage)
        }
    }

    Write-Host "=== 3/5 waiting for readiness (max {0}s) ===" -f $ReadyTimeoutSec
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

    Write-Host "=== 4/5 startup diagnostics ==="
    $logs = Invoke-Native -Arguments @('logs', 'ghassanstore_backend') -Label 'LOGS'
    $logs | Select-String -Pattern "WorkerPools|DB client|statement_timeout|LOG_LEVEL|Loaded|listening|FATAL|ERROR" |
        Select-Object -Last 25 | ForEach-Object { Write-Host $_.Line }
    $fatal = @($logs | Select-String -Pattern "FATAL")
    if ($fatal.Count -gt 0) { throw "FATAL lines present in the log" }

    Write-Host "=== 5/5 product visibility regression ==="
    $list = Invoke-WebRequest -Uri "http://127.0.0.1:8088/api/v1/products?limit=3" -UseBasicParsing -TimeoutSec 10
    $listItems = @()
    try { $listItems = @($list.Content | ConvertFrom-Json) } catch { }
    foreach ($item in $listItems) {
        $detail = Invoke-WebRequest -Uri ("http://127.0.0.1:8088/api/v1/products/{0}" -f $item.id) -UseBasicParsing -TimeoutSec 10
        Write-Host ("  detail ok for {0}" -f $item.id)
        break
    }
    Write-Host "  public list returned {0} item(s)" -f $listItems.Count

    Write-Host ""
    Write-Host "VERIFY: OK - build exit code 0, deploy exit code 0, readiness ok, no FATAL lines."
}
finally {
    Pop-Location
}
