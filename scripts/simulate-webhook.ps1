<#
.SYNOPSIS
    Mo phong cong thanh toan gui webhook HMAC-SHA256 hop le toi POST /payments/webhook.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\scripts\simulate-webhook.ps1 -InvoiceId 2 -Amount 2850000
    powershell -ExecutionPolicy Bypass -File .\scripts\simulate-webhook.ps1 -InvoiceId 2 -Amount 2850000 -TransactionId TXN-DEMO-001
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateRange(1, [long]::MaxValue)]
    [long]$InvoiceId,

    [Parameter(Mandatory = $true)]
    [ValidateRange(1, [long]::MaxValue)]
    [long]$Amount,

    [ValidateSet("SUCCESS", "FAILED")]
    [string]$Status = "SUCCESS",

    [string]$TransactionId = ("TXN-" + [guid]::NewGuid().ToString("N").Substring(0, 12).ToUpperInvariant()),

    [string]$BaseUrl = "https://localhost:8443",

    [string]$CaCert = ""
)

$ErrorActionPreference = "Stop"

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$EnvFile = Join-Path $RepoRoot ".env"

if (-not (Test-Path $EnvFile)) {
    throw "Khong tim thay tep .env tai $EnvFile. Hay chay .\scripts\setup-dev-env.ps1 truoc."
}

$webhookSecret = $null
foreach ($line in [System.IO.File]::ReadAllLines($EnvFile)) {
    $trimmed = $line.Trim()
    if ([string]::IsNullOrWhiteSpace($trimmed) -or $trimmed.StartsWith("#")) {
        continue
    }
    $eqIdx = $trimmed.IndexOf("=")
    if ($eqIdx -le 0) { continue }
    $key = $trimmed.Substring(0, $eqIdx).Trim()
    if ($key -eq "QLPT_PAYMENT_WEBHOOK_SECRET") {
        $val = $trimmed.Substring($eqIdx + 1).Trim()
        if (($val.StartsWith('"') -and $val.EndsWith('"')) -or ($val.StartsWith("'") -and $val.EndsWith("'"))) {
            $val = $val.Substring(1, $val.Length - 2)
        }
        $webhookSecret = $val
        break
    }
}

if ([string]::IsNullOrWhiteSpace($webhookSecret)) {
    throw "Khong tim thay QLPT_PAYMENT_WEBHOOK_SECRET trong $EnvFile."
}

if ([string]::IsNullOrWhiteSpace($CaCert)) {
    $CaCertPath = Join-Path $RepoRoot "certs\qlpt-dev-ca.crt"
} elseif ([System.IO.Path]::IsPathRooted($CaCert)) {
    $CaCertPath = $CaCert
} elseif (Test-Path $CaCert) {
    $CaCertPath = (Resolve-Path $CaCert).Path
} else {
    $CaCertPath = Join-Path $RepoRoot $CaCert
}

if (-not (Test-Path $CaCertPath)) {
    throw "Khong tim thay chung chi CA tai $CaCertPath. Hay chay .\scripts\setup-dev-env.ps1 truoc."
}

$timestamp = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$payload = [ordered]@{
    transactionId = $TransactionId
    orderCode     = "INV-$InvoiceId"
    amount        = $Amount
    status        = $Status
    paidAt        = $timestamp
}
$rawBody = $payload | ConvertTo-Json -Compress

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$hmac = New-Object System.Security.Cryptography.HMACSHA256
try {
    $hmac.Key = $utf8NoBom.GetBytes($webhookSecret)
    $signingInput = "$timestamp.$rawBody"
    $hashBytes = $hmac.ComputeHash($utf8NoBom.GetBytes($signingInput))
    $signature = ([BitConverter]::ToString($hashBytes)).Replace("-", "").ToLowerInvariant()
} finally {
    $hmac.Dispose()
}

$endpoint = "$($BaseUrl.TrimEnd('/'))/payments/webhook"
Write-Host "POST $endpoint"
Write-Host "  OrderCode     : INV-$InvoiceId"
Write-Host "  Amount        : $Amount"
Write-Host "  Status        : $Status"
Write-Host "  TransactionId : $TransactionId"
Write-Host "  X-Timestamp   : $timestamp"
Write-Host "  X-Signature   : $signature"

# Ghi payload ra tep tam (UTF-8 khong BOM) de curl.exe gui dung tung byte da ky HMAC
$tempBody = [System.IO.Path]::GetTempFileName()
try {
    [System.IO.File]::WriteAllText($tempBody, $rawBody, $utf8NoBom)
    $curlArgs = @(
        "--silent",
        "--show-error",
        "--cacert", $CaCertPath,
        "--request", "POST",
        "--header", "Content-Type: application/json",
        "--header", "X-Timestamp: $timestamp",
        "--header", "X-Signature: $signature",
        "--data-binary", "@$tempBody",
        "--write-out", "`nHTTP_STATUS:%{http_code}`n",
        $endpoint
    )
    & curl.exe @curlArgs
    if ($LASTEXITCODE -ne 0) {
        throw "curl.exe that bai voi exit code $LASTEXITCODE"
    }
} finally {
    if (Test-Path $tempBody) {
        Remove-Item -Path $tempBody -Force -ErrorAction SilentlyContinue
    }
}
