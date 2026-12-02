$ErrorActionPreference = "Stop"

$ENDPOINT = "http://localhost:4566"
$REGION = "us-east-1"
$TABLE_NAME = "MedicalNotes"
$FUNCTION_NAME = "medical-notes-lambda"
$ROLE_NAME = "lambda-execution-role"
$API_NAME = "MedicalNotesAPI"
$STAGE_NAME = "dev"
$JAR_PATH = "/project/lambda-service/target/lambda-service-1.0.0.jar"

function Invoke-Aws {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$ArgsList)
    $currentDir = (Get-Location).Path
    docker run --rm --network host `
        -v "${currentDir}:/project" `
        -e AWS_ACCESS_KEY_ID=test `
        -e AWS_SECRET_ACCESS_KEY=test `
        -e AWS_DEFAULT_REGION=$REGION `
        amazon/aws-cli --endpoint-url=$ENDPOINT --output json @ArgsList
}

Write-Host "1. Checking JAR file..." -ForegroundColor Cyan
if (-not (Test-Path "lambda-service/target/lambda-service-1.0.0.jar")) {
    throw "File lambda-service/target/lambda-service-1.0.0.jar not found!"
}

Write-Host "2. Creating IAM role ($ROLE_NAME)..." -ForegroundColor Cyan
$trustPolicy = '{\"Version\":\"2012-10-17\",\"Statement\":[{\"Effect\":\"Allow\",\"Principal\":{\"Service\":\"lambda.amazonaws.com\"},\"Action\":\"sts:AssumeRole\"}]}'
try {
    Invoke-Aws iam create-role --role-name $ROLE_NAME --assume-role-policy-document $trustPolicy | Out-Null
} catch {
    Write-Host "   IAM role already exists, skipping." -ForegroundColor DarkGray
}
$ROLE_ARN = "arn:aws:iam::000000000000:role/$ROLE_NAME"

Write-Host "3. Creating DynamoDB table ($TABLE_NAME)..." -ForegroundColor Cyan
$tables = (Invoke-Aws dynamodb list-tables | ConvertFrom-Json).TableNames
if ($tables -notcontains $TABLE_NAME) {
    Invoke-Aws dynamodb create-table `
        --table-name $TABLE_NAME `
        --attribute-definitions "AttributeName=id,AttributeType=S" `
        --key-schema "AttributeName=id,KeyType=HASH" `
        --billing-mode PAY_PER_REQUEST | Out-Null
    Write-Host "   Table $TABLE_NAME created." -ForegroundColor Green
} else {
    Write-Host "   Table $TABLE_NAME already exists." -ForegroundColor DarkGray
}

Write-Host "4. Deploying Lambda function ($FUNCTION_NAME)..." -ForegroundColor Cyan
$functions = (Invoke-Aws lambda list-functions | ConvertFrom-Json).Functions.FunctionName
if ($functions -contains $FUNCTION_NAME) {
    Invoke-Aws lambda delete-function --function-name $FUNCTION_NAME | Out-Null
}

$envVars = "Variables={TABLE_NAME=$TABLE_NAME,AWS_ENDPOINT_URL=http://host.docker.internal:4566}"
$lambdaJson = Invoke-Aws lambda create-function `
    --function-name $FUNCTION_NAME `
    --runtime java21 `
    --handler "com.bank.lambdaservice.handler.MedicalNoteLambdaHandler::handleRequest" `
    --role $ROLE_ARN `
    --zip-file "fileb://$JAR_PATH" `
    --timeout 30 `
    --memory-size 512 `
    --environment $envVars | ConvertFrom-Json

$LAMBDA_ARN = $lambdaJson.FunctionArn
Write-Host "   Lambda ARN: $LAMBDA_ARN" -ForegroundColor Green

Write-Host "5. Configuring API Gateway ($API_NAME)..." -ForegroundColor Cyan
$existingApis = (Invoke-Aws apigateway get-rest-apis | ConvertFrom-Json).items
foreach ($api in $existingApis) {
    if ($api.name -eq $API_NAME) {
        Invoke-Aws apigateway delete-rest-api --rest-api-id $api.id | Out-Null
    }
}

$restApi = Invoke-Aws apigateway create-rest-api --name $API_NAME | ConvertFrom-Json
$API_ID = $restApi.id

$resources = Invoke-Aws apigateway get-resources --rest-api-id $API_ID | ConvertFrom-Json
$ROOT_ID = ($resources.items | Where-Object { $_.path -eq "/" }).id

$notesResource = Invoke-Aws apigateway create-resource --rest-api-id $API_ID --parent-id $ROOT_ID --path-part "notes" | ConvertFrom-Json
$NOTES_ID = $notesResource.id

$noteByIdResource = Invoke-Aws apigateway create-resource --rest-api-id $API_ID --parent-id $NOTES_ID --path-part "{id}" | ConvertFrom-Json
$NOTE_ITEM_ID = $noteByIdResource.id

$LAMBDA_URI = "arn:aws:apigateway:${REGION}:lambda:path/2015-03-31/functions/${LAMBDA_ARN}/invocations"

function Add-ProxyMethod {
    param([string]$ResourceId, [string]$HttpMethod)
    Invoke-Aws apigateway put-method `
        --rest-api-id $API_ID `
        --resource-id $ResourceId `
        --http-method $HttpMethod `
        --authorization-type "NONE" | Out-Null

    Invoke-Aws apigateway put-integration `
        --rest-api-id $API_ID `
        --resource-id $ResourceId `
        --http-method $HttpMethod `
        --type AWS_PROXY `
        --integration-http-method POST `
        --uri $LAMBDA_URI | Out-Null
}

Add-ProxyMethod -ResourceId $NOTES_ID -HttpMethod "POST"
Add-ProxyMethod -ResourceId $NOTES_ID -HttpMethod "GET"
Add-ProxyMethod -ResourceId $NOTE_ITEM_ID -HttpMethod "GET"
Add-ProxyMethod -ResourceId $NOTE_ITEM_ID -HttpMethod "DELETE"

Invoke-Aws lambda add-permission `
    --function-name $FUNCTION_NAME `
    --statement-id "apigateway-invoke-permission" `
    --action "lambda:InvokeFunction" `
    --principal "apigateway.amazonaws.com" `
    --source-arn "arn:aws:execute-api:${REGION}:000000000000:${API_ID}/*/*/*" | Out-Null

Invoke-Aws apigateway create-deployment --rest-api-id $API_ID --stage-name $STAGE_NAME | Out-Null

$BASE_URL = "$ENDPOINT/restapis/$API_ID/$STAGE_NAME/_user_request_/notes"
Write-Host "`n========================================================" -ForegroundColor Green
Write-Host "Deployment completed successfully!" -ForegroundColor Green
Write-Host "Base URL API: $BASE_URL" -ForegroundColor Yellow
Write-Host "========================================================" -ForegroundColor Green