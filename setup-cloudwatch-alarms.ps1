$ErrorActionPreference = "Stop"

$ENDPOINT = "http://localhost:4566"
$REGION = "us-east-1"
$NAMESPACE = "MedicineSystem/NotesService"

function Invoke-Aws {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$ArgsList)
    docker run --rm --network host `
        -e AWS_ACCESS_KEY_ID=test `
        -e AWS_SECRET_ACCESS_KEY=test `
        -e AWS_DEFAULT_REGION=$REGION `
        amazon/aws-cli:2.17.58 --endpoint-url=$ENDPOINT --output json @ArgsList
}

Write-Host "1. Creating CloudWatch Alarm for High Error Count (> 5 errors / min)..." -ForegroundColor Cyan
Invoke-Aws cloudwatch put-metric-alarm `
    --alarm-name "NotesService-HighErrorCount-Alarm" `
    --alarm-description "Triggers when ErrorCount exceeds 5 within a 60-second period" `
    --namespace $NAMESPACE `
    --metric-name "ErrorCount" `
    --dimensions "Name=Service,Value=notes-service" `
    --statistic "Sum" `
    --period 60 `
    --evaluation-periods 1 `
    --threshold 5 `
    --comparison-operator "GreaterThanThreshold" `
    --treat-missing-data "notBreaching" | Out-Null

Write-Host "2. Creating CloudWatch Alarm for High Response Latency (> 250 ms avg)..." -ForegroundColor Cyan
Invoke-Aws cloudwatch put-metric-alarm `
    --alarm-name "NotesService-HighLatency-Alarm" `
    --alarm-description "Triggers when average ResponseLatency exceeds 250 ms within 60 seconds" `
    --namespace $NAMESPACE `
    --metric-name "ResponseLatency" `
    --dimensions "Name=Service,Value=notes-service" `
    --statistic "Average" `
    --period 60 `
    --evaluation-periods 1 `
    --threshold 250 `
    --comparison-operator "GreaterThanThreshold" `
    --treat-missing-data "notBreaching" | Out-Null

Write-Host "`n3. Current CloudWatch Alarms state:" -ForegroundColor Green
$alarms = (Invoke-Aws cloudwatch describe-alarms | ConvertFrom-Json).MetricAlarms
$alarms | Select-Object AlarmName, MetricName, Statistic, Threshold, StateValue, StateReason | Format-Table -AutoSize