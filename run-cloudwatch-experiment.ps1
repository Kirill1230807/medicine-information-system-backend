$ErrorActionPreference = "Stop"

$ENDPOINT = "http://localhost:4566"
$REGION = "us-east-1"
$LB_URL = "http://localhost:8090/notes"

function Invoke-Aws {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$ArgsList)
    docker run --rm --network host `
        -e AWS_ACCESS_KEY_ID=test `
        -e AWS_SECRET_ACCESS_KEY=test `
        -e AWS_DEFAULT_REGION=$REGION `
        amazon/aws-cli:2.17.58 --endpoint-url=$ENDPOINT --output json @ArgsList
}

function Show-Alarms {
    param([string]$Label)
    Write-Host "`n--- CloudWatch Alarms ($Label) ---" -ForegroundColor Magenta
    $alarms = (Invoke-Aws cloudwatch describe-alarms | ConvertFrom-Json).MetricAlarms
    $alarms | Select-Object AlarmName, StateValue, StateReason | Format-Table -AutoSize
}

function Send-TrafficBatch {
    param(
        [string]$PhaseName,
        [int]$Count,
        [double]$ErrorRate = 0.0,
        [int]$DelayMs = 0,
        [int]$SleepMs = 150
    )

    $okCount = 0
    $errCount = 0
    $swTotal = [System.Diagnostics.Stopwatch]::StartNew()
    $rand = New-Object System.Random

    for ($i = 1; $i -le $Count; $i++) {
        $headers = @{}
        if ($DelayMs -gt 0) {
            $headers["X-Simulate-Delay"] = "$DelayMs"
        }
        if ($ErrorRate -gt 0.0 -and $rand.NextDouble() -lt $ErrorRate) {
            $headers["X-Simulate-Error"] = "true"
        }

        try {
            if ($i % 4 -eq 1) {
                $body = @{
                    patientId  = "patient-$i"
                    doctorName = "Dr. Kovalenko"
                    diagnosis  = "Monitoring Check ($PhaseName) #$i"
                    note       = "Automated CloudWatch load test"
                } | ConvertTo-Json -Compress

                Invoke-RestMethod -Uri $LB_URL -Method Post -Headers $headers -ContentType "application/json" -Body $body | Out-Null
            } else {
                Invoke-RestMethod -Uri $LB_URL -Method Get -Headers $headers | Out-Null
            }
            $okCount++
        } catch {
            $errCount++
        }

        if ($SleepMs -gt 0) {
            Start-Sleep -Milliseconds $SleepMs
        }
    }

    $swTotal.Stop()
    Write-Host ("[{0}] Sent={1}, Success(2xx)={2}, Errors(5xx)={3}, TotalTime={4}s" -f `
        $PhaseName, $Count, $okCount, $errCount, [math]::Round($swTotal.Elapsed.TotalSeconds, 2)) -ForegroundColor Cyan
}

Write-Host "==========================================================" -ForegroundColor Green
Write-Host "PHASE 1: Normal Controlled Load (Baseline)" -ForegroundColor Green
Write-Host "==========================================================" -ForegroundColor Green
Send-TrafficBatch -PhaseName "Phase-1-Normal" -Count 30 -ErrorRate 0.0 -DelayMs 0 -SleepMs 150
Start-Sleep -Seconds 5
Show-Alarms -Label "After Phase 1 (Normal)"

Write-Host "`nWaiting 65 seconds for next 1-minute CloudWatch evaluation window..." -ForegroundColor DarkGray
Start-Sleep -Seconds 65

Write-Host "==========================================================" -ForegroundColor Red
Write-Host "PHASE 2: Fault Injection (High Error Rate + High Latency)" -ForegroundColor Red
Write-Host "==========================================================" -ForegroundColor Red
Send-TrafficBatch -PhaseName "Phase-2-Fault" -Count 35 -ErrorRate 0.65 -DelayMs 350 -SleepMs 100
Start-Sleep -Seconds 5
Show-Alarms -Label "After Phase 2 (Fault Injection -> Expected ALARM)"

Write-Host "`nWaiting 65 seconds for recovery window..." -ForegroundColor DarkGray
Start-Sleep -Seconds 65

Write-Host "==========================================================" -ForegroundColor Green
Write-Host "PHASE 3: Recovery (Normal Traffic Restored)" -ForegroundColor Green
Write-Host "==========================================================" -ForegroundColor Green
Send-TrafficBatch -PhaseName "Phase-3-Recovery" -Count 30 -ErrorRate 0.0 -DelayMs 0 -SleepMs 150
Start-Sleep -Seconds 5
Show-Alarms -Label "After Phase 3 (Recovery -> Expected OK)"