$ErrorActionPreference = "Stop"

$ENDPOINT = "http://localhost:4566"
$REGION = "us-east-1"
$NAMESPACE = "MedicineSystem/NotesService"

function Invoke-Aws {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$ArgsList)
    $currentDir = (Get-Location).Path
    docker run --rm --network host `
        -v "${currentDir}:/project" `
        -e AWS_ACCESS_KEY_ID=test `
        -e AWS_SECRET_ACCESS_KEY=test `
        -e AWS_DEFAULT_REGION=$REGION `
        amazon/aws-cli:2.17.58 --endpoint-url=$ENDPOINT --output json @ArgsList
}

$endTime = (Get-Date).ToUniversalTime().AddMinutes(1).ToString("yyyy-MM-ddTHH:mm:ssZ")
$startTime = (Get-Date).ToUniversalTime().AddMinutes(-15).ToString("yyyy-MM-ddTHH:mm:ssZ")

Write-Host "1. Fetching metrics via GetMetricStatistics ($startTime .. $endTime)..." -ForegroundColor Cyan

$reqStats = (Invoke-Aws cloudwatch get-metric-statistics `
    --namespace $NAMESPACE `
    --metric-name "RequestCount" `
    --dimensions "Name=Service,Value=notes-service" `
    --start-time $startTime `
    --end-time $endTime `
    --period 60 `
    --statistics "Sum" | ConvertFrom-Json).Datapoints | Sort-Object Timestamp

$errStats = (Invoke-Aws cloudwatch get-metric-statistics `
    --namespace $NAMESPACE `
    --metric-name "ErrorCount" `
    --dimensions "Name=Service,Value=notes-service" `
    --start-time $startTime `
    --end-time $endTime `
    --period 60 `
    --statistics "Sum" | ConvertFrom-Json).Datapoints | Sort-Object Timestamp

$latStats = (Invoke-Aws cloudwatch get-metric-statistics `
    --namespace $NAMESPACE `
    --metric-name "ResponseLatency" `
    --dimensions "Name=Service,Value=notes-service" `
    --start-time $startTime `
    --end-time $endTime `
    --period 60 `
    --statistics "Average" "Maximum" | ConvertFrom-Json).Datapoints | Sort-Object Timestamp

Write-Host "2. Fetching batch metrics & ErrorRate via GetMetricData..." -ForegroundColor Cyan
$metricQueries = @(
    @{
        Id = "m_req"
        MetricStat = @{
            Metric = @{
                Namespace = $NAMESPACE
                MetricName = "RequestCount"
                Dimensions = @(@{ Name = "Service"; Value = "notes-service" })
            }
            Period = 60
            Stat = "Sum"
        }
        ReturnData = $true
    },
    @{
        Id = "m_err"
        MetricStat = @{
            Metric = @{
                Namespace = $NAMESPACE
                MetricName = "ErrorCount"
                Dimensions = @(@{ Name = "Service"; Value = "notes-service" })
            }
            Period = 60
            Stat = "Sum"
        }
        ReturnData = $true
    },
    @{
        Id = "m_lat"
        MetricStat = @{
            Metric = @{
                Namespace = $NAMESPACE
                MetricName = "ResponseLatency"
                Dimensions = @(@{ Name = "Service"; Value = "notes-service" })
            }
            Period = 60
            Stat = "Average"
        }
        ReturnData = $true
    },
    @{
        Id = "e_err_rate"
        Expression = "IF(m_req > 0, (m_err / m_req) * 100, 0)"
        Label = "ErrorRatePercent"
        ReturnData = $true
    }
) | ConvertTo-Json -Depth 10 -Compress

$metricDataResult = Invoke-Aws cloudwatch get-metric-data `
    --start-time $startTime `
    --end-time $endTime `
    --metric-data-queries $metricQueries | ConvertFrom-Json

Write-Host "`nGetMetricData results:" -ForegroundColor DarkCyan
$metricDataResult.MetricDataResults | ForEach-Object {
    Write-Host ("   Metric [{0}]: Timestamps={1}, Values={2}" -f $_.Id, ($_.Timestamps -join ", "), ($_.Values -join ", "))
}

# Об'єднання даних по часових інтервалах
$allTimestamps = @()
$allTimestamps += $reqStats | ForEach-Object { $_.Timestamp }
$allTimestamps += $errStats | ForEach-Object { $_.Timestamp }
$allTimestamps += $latStats | ForEach-Object { $_.Timestamp }
$uniqueTimestamps = $allTimestamps | Sort-Object -Unique

$rows = @()
$totalRequests = 0.0
$totalErrors = 0.0
$weightedLatencySum = 0.0

foreach ($ts in $uniqueTimestamps) {
    $r = ($reqStats | Where-Object { $_.Timestamp -eq $ts } | Select-Object -First 1)
    $e = ($errStats | Where-Object { $_.Timestamp -eq $ts } | Select-Object -First 1)
    $l = ($latStats | Where-Object { $_.Timestamp -eq $ts } | Select-Object -First 1)

    $reqCount = if ($r) { [double]$r.Sum } else { 0.0 }
    $errCount = if ($e) { [double]$e.Sum } else { 0.0 }
    $avgLat   = if ($l) { [math]::Round([double]$l.Average, 2) } else { 0.0 }
    $maxLat   = if ($l) { [math]::Round([double]$l.Maximum, 2) } else { 0.0 }
    $errRate  = if ($reqCount -gt 0) { [math]::Round(($errCount / $reqCount) * 100.0, 2) } else { 0.0 }

    $totalRequests += $reqCount
    $totalErrors += $errCount
    $weightedLatencySum += ($avgLat * $reqCount)

    $localTimeLabel = ([DateTime]::Parse($ts)).ToLocalTime().ToString("HH:mm:ss")

    $rows += [PSCustomObject]@{
        IntervalUTC      = $ts
        IntervalLocal    = $localTimeLabel
        RequestCount     = [int]$reqCount
        ErrorCount       = [int]$errCount
        ErrorRatePercent = $errRate
        AvgLatencyMs     = $avgLat
        MaxLatencyMs     = $maxLat
    }
}

Write-Host "`n==========================================================================" -ForegroundColor Green
Write-Host "3. INTERVAL METRICS SUMMARY (1-Minute Windows)" -ForegroundColor Green
Write-Host "==========================================================================" -ForegroundColor Green
$rows | Format-Table -AutoSize

$overallErrorRate = if ($totalRequests -gt 0) { [math]::Round(($totalErrors / $totalRequests) * 100.0, 2) } else { 0.0 }
$overallAvgLatency = if ($totalRequests -gt 0) { [math]::Round($weightedLatencySum / $totalRequests, 2) } else { 0.0 }

Write-Host "==========================================================================" -ForegroundColor Yellow
Write-Host ("TOTAL PERIOD SUMMARY: Requests={0}, Errors={1}, ErrorRate={2}%, AvgLatency={3} ms" -f `
    [int]$totalRequests, [int]$totalErrors, $overallErrorRate, $overallAvgLatency) -ForegroundColor Yellow
Write-Host "==========================================================================" -ForegroundColor Yellow

$rows | Export-Csv -Path "cloudwatch_metrics_summary.csv" -NoTypeInformation -Encoding UTF8

# Генерація HTML-сторінки з графіками (Chart.js)
$labelsJson  = ($rows | ForEach-Object { "`"$($_.IntervalLocal)`"" }) -join ","
$reqJson     = ($rows | ForEach-Object { $_.RequestCount }) -join ","
$errRateJson = ($rows | ForEach-Object { $_.ErrorRatePercent }) -join ","
$latJson     = ($rows | ForEach-Object { $_.AvgLatencyMs }) -join ","

$html = @"
<!DOCTYPE html>
<html lang="uk">
<head>
  <meta charset="UTF-8" />
  <title>CloudWatch Metrics Dashboard — MedicineSystem/NotesService</title>
  <script src="https://cdn.jsdelivr.net/npm/chart.js"></script>
  <style>
    body { font-family: Segoe UI, Arial, sans-serif; margin: 24px; background: #f8fafc; color: #1e293b; }
    h1 { margin-bottom: 4px; }
    .subtitle { color: #64748b; margin-bottom: 20px; }
    .kpi-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 16px; margin-bottom: 24px; }
    .kpi { background: #fff; border-radius: 10px; padding: 16px; box-shadow: 0 1px 4px rgba(0,0,0,0.08); }
    .kpi .label { font-size: 13px; color: #64748b; }
    .kpi .val { font-size: 26px; font-weight: 700; margin-top: 6px; }
    .charts { display: grid; grid-template-columns: 1fr; gap: 24px; }
    .card { background: #fff; border-radius: 10px; padding: 20px; box-shadow: 0 1px 4px rgba(0,0,0,0.08); }
  </style>
</head>
<body>
  <h1>Amazon CloudWatch Metrics — MedicineSystem/NotesService</h1>
  <div class="subtitle">LocalStack Monitoring & Alarm Analysis (Лабораторна робота №10)</div>

  <div class="kpi-grid">
    <div class="kpi"><div class="label">Усього оброблених запитів</div><div class="val">$([int]$totalRequests)</div></div>
    <div class="kpi"><div class="label">Усього помилок (5xx)</div><div class="val" style="color:#dc2626">$([int]$totalErrors)</div></div>
    <div class="kpi"><div class="label">Загальна частка помилок</div><div class="val" style="color:#d97706">$overallErrorRate %</div></div>
    <div class="kpi"><div class="label">Середній час відповіді</div><div class="val" style="color:#2563eb">$overallAvgLatency ms</div></div>
  </div>

  <div class="charts">
    <div class="card"><h3>1. Кількість оброблених запитів за 1-хвилинний інтервал (RequestCount)</h3><canvas id="reqChart" height="90"></canvas></div>
    <div class="card"><h3>2. Частка помилок за інтервал, % (ErrorRate vs Alarm Threshold)</h3><canvas id="errChart" height="90"></canvas></div>
    <div class="card"><h3>3. Середній час відповіді, мс (ResponseLatency vs 250 ms Threshold)</h3><canvas id="latChart" height="90"></canvas></div>
  </div>

  <script>
    const labels = [$labelsJson];
    new Chart(document.getElementById('reqChart'), {
      type: 'bar',
      data: { labels, datasets: [{ label: 'RequestCount (Sum)', data: [$reqJson], backgroundColor: '#3b82f6' }] }
    });
    new Chart(document.getElementById('errChart'), {
      type: 'line',
      data: {
        labels,
        datasets: [
          { label: 'Error Rate (%)', data: [$errRateJson], borderColor: '#dc2626', backgroundColor: 'rgba(220,38,38,0.15)', fill: true, tension: 0.25 }
        ]
      }
    });
    new Chart(document.getElementById('latChart'), {
      type: 'line',
      data: {
        labels,
        datasets: [
          { label: 'Avg ResponseLatency (ms)', data: [$latJson], borderColor: '#2563eb', backgroundColor: 'rgba(37,99,235,0.12)', fill: true, tension: 0.25 },
          { label: 'Alarm Threshold (250 ms)', data: labels.map(() => 250), borderColor: '#f59e0b', borderDash: [6, 6], pointRadius: 0 }
        ]
      }
    });
  </script>
</body>
</html>
"@

$html | Set-Content -Path "cloudwatch_charts.html" -Encoding UTF8
Write-Host "`nGenerated: cloudwatch_metrics_summary.csv and cloudwatch_charts.html" -ForegroundColor Green