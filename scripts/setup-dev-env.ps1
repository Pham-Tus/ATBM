<#
.SYNOPSIS
    Khoi tao moi truong phat trien cho Smart Nha Tro (ATBM):
    1. Sinh tep .env voi cac khoa bi mat 256-bit ngau nhien (idempotent).
    2. Sinh Local Root CA (X.509 v3) va chung chi TLS Server (hieu luc 825 ngay, SAN gom localhost, 127.0.0.1, 10.0.2.2 va IP LAN).
    3. Sao chep CHUNG CHI CONG KHAI cua Root CA sang app/src/debug/res/raw/qlpt_dev_ca.pem cho Android debug build.

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\scripts\setup-dev-env.ps1
    powershell -ExecutionPolicy Bypass -File .\scripts\setup-dev-env.ps1 -ExtraIps 192.168.1.50 -ForceCerts
#>
[CmdletBinding()]
param(
    [string[]]$ExtraIps = @(),
    [switch]$ForceCerts,
    [switch]$ForceCa,
    [switch]$ForceEnv
)

$ErrorActionPreference = "Stop"

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$EnvFile = Join-Path $RepoRoot ".env"
$CertsDir = Join-Path $RepoRoot "certs"
$AndroidRawDir = Join-Path $RepoRoot "app\src\debug\res\raw"
$AndroidCaTarget = Join-Path $AndroidRawDir "qlpt_dev_ca.pem"

$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)

function Write-Utf8NoBom([string]$Path, [string]$Content) {
    $parent = Split-Path -Parent $Path
    if ($parent -and -not (Test-Path $parent)) {
        New-Item -ItemType Directory -Path $parent -Force | Out-Null
    }
    $normalized = $Content -replace "`r`n", "`n"
    [System.IO.File]::WriteAllText($Path, $normalized, $Utf8NoBom)
}

function New-RandomBytes([int]$Length) {
    $bytes = New-Object byte[] $Length
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $rng.GetBytes($bytes)
    } finally {
        $rng.Dispose()
    }
    return $bytes
}

function New-RandomBase64([int]$ByteLength = 32) {
    return [Convert]::ToBase64String((New-RandomBytes -Length $ByteLength))
}

function New-RandomHex([int]$ByteLength = 24) {
    return ([BitConverter]::ToString((New-RandomBytes -Length $ByteLength))).Replace("-", "").ToLowerInvariant()
}

function Get-HostLanIPv4Addresses {
    $ips = New-Object System.Collections.Generic.List[string]
    try {
        $netIps = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction Stop |
            Where-Object {
                $_.IPAddress -notlike '127.*' -and
                $_.IPAddress -notlike '169.254.*' -and
                $_.IPAddress -ne '0.0.0.0' -and
                $_.InterfaceAlias -notmatch 'vEthernet|WSL|Loopback|Docker'
            } |
            Select-Object -ExpandProperty IPAddress
        foreach ($ip in $netIps) {
            if ($ip -and -not $ips.Contains($ip)) {
                [void]$ips.Add($ip)
            }
        }
    } catch {
        # Fallback below when Get-NetIPAddress is unavailable
    }

    if ($ips.Count -eq 0) {
        try {
            $dnsIps = [System.Net.Dns]::GetHostAddresses([System.Net.Dns]::GetHostName()) |
                Where-Object {
                    $_.AddressFamily -eq [System.Net.Sockets.AddressFamily]::InterNetwork -and
                    $_.IPAddressToString -notlike '127.*' -and
                    $_.IPAddressToString -notlike '169.254.*'
                } |
                ForEach-Object { $_.IPAddressToString }
            foreach ($ip in $dnsIps) {
                if ($ip -and -not $ips.Contains($ip)) {
                    [void]$ips.Add($ip)
                }
            }
        } catch {
            # Ignore DNS fallback failure
        }
    }

    return $ips.ToArray()
}

function Resolve-OpenSslRunner {
    $cmd = Get-Command openssl -ErrorAction SilentlyContinue
    if ($cmd) {
        return @{ Mode = "Local"; Path = $cmd.Source }
    }

    $candidates = @(
        "C:\Program Files\Git\mingw64\bin\openssl.exe",
        "C:\Program Files\Git\usr\bin\openssl.exe"
    )
    foreach ($candidate in $candidates) {
        if (Test-Path $candidate) {
            return @{ Mode = "Local"; Path = $candidate }
        }
    }

    $dockerCmd = Get-Command docker -ErrorAction SilentlyContinue
    if ($dockerCmd) {
        return @{ Mode = "Docker"; Path = $dockerCmd.Source }
    }

    throw "Khong tim thay openssl (hoac Git for Windows / Docker) de sinh chung chi TLS."
}

function Invoke-OpenSsl([hashtable]$Runner, [string]$WorkingDir, [string[]]$Arguments) {
    if ($Runner.Mode -eq "Local") {
        Push-Location $WorkingDir
        try {
            & $Runner.Path @Arguments
            if ($LASTEXITCODE -ne 0) {
                throw "openssl that bai (exit code $LASTEXITCODE): $($Arguments -join ' ')"
            }
        } finally {
            Pop-Location
        }
    } else {
        & $Runner.Path run --rm -v "${WorkingDir}:/certs" -w /certs alpine/openssl @Arguments
        if ($LASTEXITCODE -ne 0) {
            throw "docker alpine/openssl that bai (exit code $LASTEXITCODE): $($Arguments -join ' ')"
        }
    }
}

# --- Step 1: Create .env idempotently ---
if ($ForceEnv -or -not (Test-Path $EnvFile)) {
    $dbPassword = New-RandomHex -ByteLength 24
    $jwtSecretB64 = New-RandomBase64 -ByteLength 32
    $piiKeyB64 = New-RandomBase64 -ByteLength 32
    $piiIndexKeyB64 = New-RandomBase64 -ByteLength 32
    $webhookSecret = New-RandomHex -ByteLength 32
    # Tien to "Qlpt1" bao dam luon co ca chu va so
    $initialPassword = "Qlpt1" + (New-RandomHex -ByteLength 8)

    $envContent = @"
# Auto-generated by scripts/setup-dev-env.ps1 — DO NOT COMMIT THIS FILE
QLPT_DB_NAME=qlpt
QLPT_DB_USER=qlpt_app
QLPT_DB_PASSWORD=$dbPassword
QLPT_JWT_SECRET_B64=$jwtSecretB64
QLPT_PII_KEY_B64=$piiKeyB64
QLPT_PII_INDEX_KEY_B64=$piiIndexKeyB64
QLPT_PAYMENT_WEBHOOK_SECRET=$webhookSecret
QLPT_INITIAL_PASSWORD=$initialPassword
QLPT_S3_BUCKET=
QLPT_S3_REGION=ap-southeast-1
"@
    Write-Utf8NoBom -Path $EnvFile -Content ($envContent + "`n")
    Write-Host "[OK] Da sinh tep .env voi cac khoa ngau nhien 256-bit tai: $EnvFile"
    Write-Host "     Mat khau ban dau cua admin / an / binh (chi dung khi database con trong), xem bang lenh:"
    Write-Host "     Select-String QLPT_INITIAL_PASSWORD .env"
} else {
    Write-Host "[SKIP] Tep .env da ton tai (dung -ForceEnv neu muon tao lai): $EnvFile"
}

# --- Step 2: Detect SAN IPv4 addresses ---
$sanIps = New-Object System.Collections.Generic.List[string]
foreach ($baseIp in @("127.0.0.1", "10.0.2.2")) {
    [void]$sanIps.Add($baseIp)
}

$detectedLanIps = @(Get-HostLanIPv4Addresses)
foreach ($ip in $detectedLanIps) {
    if ($ip -and -not $sanIps.Contains($ip)) {
        [void]$sanIps.Add($ip)
    }
}

foreach ($rawExtra in $ExtraIps) {
    if ([string]::IsNullOrWhiteSpace($rawExtra)) { continue }
    $trimmed = $rawExtra.Trim()
    $parsedIp = $null
    if (-not [System.Net.IPAddress]::TryParse($trimmed, [ref]$parsedIp) -or
        $parsedIp.AddressFamily -ne [System.Net.Sockets.AddressFamily]::InterNetwork) {
        throw "Gia tri -ExtraIps khong phai dia chi IPv4 hop le: $trimmed"
    }
    if (-not $sanIps.Contains($trimmed)) {
        [void]$sanIps.Add($trimmed)
    }
}

# --- Step 3: Generate Local Root CA & Server TLS cert (X.509 v3) ---
if (-not (Test-Path $CertsDir)) {
    New-Item -ItemType Directory -Path $CertsDir -Force | Out-Null
}

$caKey = Join-Path $CertsDir "qlpt-dev-ca.key"
$caCrt = Join-Path $CertsDir "qlpt-dev-ca.crt"
$serverKey = Join-Path $CertsDir "server.key"
$serverCrt = Join-Path $CertsDir "server.crt"

$needCa = $ForceCa -or -not ((Test-Path $caKey) -and (Test-Path $caCrt))
$needServer = $needCa -or $ForceCerts -or -not ((Test-Path $serverKey) -and (Test-Path $serverCrt))

if ($needCa -or $needServer) {
    $openSsl = Resolve-OpenSslRunner
    Write-Host "[INFO] Su dung OpenSSL ($($openSsl.Mode)): $($openSsl.Path)"

    $caConf = Join-Path $CertsDir "ca.cnf"
    $serverConf = Join-Path $CertsDir "server.cnf"
    $serverCsr = Join-Path $CertsDir "server.csr"
    $caSrl = Join-Path $CertsDir "qlpt-dev-ca.srl"

    try {
        if ($needCa) {
            $caConfContent = @"
[req]
default_bits       = 4096
prompt             = no
default_md         = sha256
distinguished_name = dn
x509_extensions    = v3_ca

[dn]
C  = VN
O  = QLPT ATBM Dev
CN = Smart Nha Tro Dev Root CA

[v3_ca]
basicConstraints       = critical, CA:TRUE
keyUsage               = critical, keyCertSign, cRLSign
subjectKeyIdentifier   = hash
authorityKeyIdentifier = keyid:always,issuer
"@
            Write-Utf8NoBom -Path $caConf -Content ($caConfContent + "`n")
            Invoke-OpenSsl -Runner $openSsl -WorkingDir $CertsDir -Arguments @(
                "req", "-x509", "-newkey", "rsa:4096", "-nodes",
                "-keyout", "qlpt-dev-ca.key",
                "-out", "qlpt-dev-ca.crt",
                "-days", "3650",
                "-config", "ca.cnf",
                "-extensions", "v3_ca"
            )
            Write-Host "[OK] Da sinh Local Root CA (hieu luc 3650 ngay): $caCrt"
        }

        if ($needServer) {
            $altNameLines = New-Object System.Collections.Generic.List[string]
            [void]$altNameLines.Add("DNS.1 = localhost")
            $idx = 1
            foreach ($ip in $sanIps) {
                [void]$altNameLines.Add("IP.$idx = $ip")
                $idx++
            }
            $altNamesBlock = $altNameLines -join "`n"

            $serverConfContent = @"
[req]
default_bits       = 2048
prompt             = no
default_md         = sha256
distinguished_name = dn

[dn]
C  = VN
O  = QLPT ATBM Dev
CN = localhost

[v3_server]
basicConstraints       = critical, CA:FALSE
keyUsage               = critical, digitalSignature, keyEncipherment
extendedKeyUsage       = serverAuth
subjectKeyIdentifier   = hash
authorityKeyIdentifier = keyid,issuer
subjectAltName         = @alt_names

[alt_names]
$altNamesBlock
"@
            Write-Utf8NoBom -Path $serverConf -Content ($serverConfContent + "`n")
            Invoke-OpenSsl -Runner $openSsl -WorkingDir $CertsDir -Arguments @(
                "req", "-new", "-newkey", "rsa:2048", "-nodes",
                "-keyout", "server.key",
                "-out", "server.csr",
                "-config", "server.cnf"
            )
            Invoke-OpenSsl -Runner $openSsl -WorkingDir $CertsDir -Arguments @(
                "x509", "-req",
                "-in", "server.csr",
                "-CA", "qlpt-dev-ca.crt",
                "-CAkey", "qlpt-dev-ca.key",
                "-CAcreateserial",
                "-out", "server.crt",
                "-days", "825",
                "-sha256",
                "-extfile", "server.cnf",
                "-extensions", "v3_server"
            )
            Invoke-OpenSsl -Runner $openSsl -WorkingDir $CertsDir -Arguments @(
                "verify", "-CAfile", "qlpt-dev-ca.crt", "server.crt"
            )
            Write-Host "[OK] Da sinh chung chi TLS Server (hieu luc 825 ngay): $serverCrt"
        }
    } finally {
        foreach ($tmp in @($caConf, $serverConf, $serverCsr, $caSrl)) {
            if (Test-Path $tmp) {
                Remove-Item -Path $tmp -Force -ErrorAction SilentlyContinue
            }
        }
    }
} else {
    Write-Host "[SKIP] Chung chi TLS da ton tai (dung -ForceCerts de tao lai server cert voi IP LAN moi)."
}

# --- Step 4: Copy ONLY public Root CA certificate to Android debug raw resource ---
$caPemText = [System.IO.File]::ReadAllText($caCrt, $Utf8NoBom)
if ($caPemText -notmatch "BEGIN CERTIFICATE" -or $caPemText -match "PRIVATE KEY") {
    throw "Tep Root CA khong hop le hoac chua khoa bi mat: $caCrt"
}
Write-Utf8NoBom -Path $AndroidCaTarget -Content $caPemText
Write-Host "[OK] Da sao chep chung chi cong khai Root CA sang: $AndroidCaTarget"

Write-Host ""
Write-Host "=== Hoan tat thiet lap moi truong phat trien ==="
Write-Host "SAN IPv4 trong server.crt: $($sanIps -join ', ')"
Write-Host "URL may chu HTTPS:"
Write-Host "  - Host / curl       : https://localhost:8443/"
Write-Host "  - Android Emulator  : https://10.0.2.2:8443/"
foreach ($lanIp in $detectedLanIps) {
    Write-Host "  - Dien thoai Wi-Fi  : https://${lanIp}:8443/"
}
Write-Host "Khoi chay he thong: docker compose up -d --build"
