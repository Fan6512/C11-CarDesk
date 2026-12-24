# ASCII-only script (UTF-8 safe on Windows PowerShell 5.1).
# Checks JDK (17 or 21 required by Gradle 8.9 / AGP 8.5.2) and Android SDK (platform 30).
param(
    [string]$JavaHome = "",
    [string]$SdkDir = ""
)

$ErrorActionPreference = "Continue"
$ok = $true

function Get-JavaMajor([string]$javaExe) {
    if (-not (Test-Path $javaExe)) { return 0 }
    $out = & $javaExe -version 2>&1 | Out-String
    if ($out -match '"(\d+)\.(\d+)') {
        $maj = [int]$Matches[1]
        if ($maj -eq 1) { return [int]$Matches[2] }
        return $maj
    }
    return 0
}

Write-Host "=== C11EVDesk Environment Check ==="

# 1. Locate JDK 17..21
$candidates = @()
if ($JavaHome) { $candidates += $JavaHome }
if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
$candidates += @(
    "C:\Program Files\Java\jdk-17",
    "C:\Program Files\Java\jdk-21",
    "C:\Program Files\Eclipse Adoptium\jdk-17",
    "C:\Program Files\Eclipse Adoptium\jdk-21",
    "C:\Program Files\Microsoft\jdk-17",
    "C:\Program Files\Microsoft\jdk-21",
    "C:\Program Files\Android\Android Studio\jbr"
)

$foundJdk = ""
foreach ($c in $candidates) {
    $jexe = Join-Path $c "bin\java.exe"
    $maj = Get-JavaMajor $jexe
    if ($maj -gt 0) {
        Write-Host ("JDK candidate: {0} -> version {1}" -f $c, $maj)
        if ($maj -ge 17 -and $maj -le 21 -and -not $foundJdk) { $foundJdk = $c }
    }
}

if ($foundJdk) {
    Write-Host ("[OK] Usable JDK (17..21): {0}" -f $foundJdk) -ForegroundColor Green
} else {
    $ok = $false
    Write-Host "[FAIL] No JDK 17 or 21 found. Gradle 8.9 / AGP 8.5.2 cannot run on JDK 8 or JDK 25." -ForegroundColor Red
    Write-Host "       Fix: install Temurin/Microsoft OpenJDK 17, then pass -JavaHome <path> or set JAVA_HOME."
}

# 2. Locate Android SDK
$sdk = $SdkDir
if (-not $sdk) {
    $lp = Join-Path $PSScriptRoot "..\local.properties"
    if (Test-Path $lp) {
        $line = Get-Content $lp | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
        if ($line) { $sdk = ($line -replace '^sdk\.dir=', '') -replace '\\:', ':' -replace '\\\\', '\' }
    }
}
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }

Write-Host ("SDK dir: {0}" -f $sdk)
if (-not (Test-Path $sdk)) {
    $ok = $false
    Write-Host "[FAIL] Android SDK directory not found." -ForegroundColor Red
} else {
    $p30 = Join-Path $sdk "platforms\android-30\android.jar"
    if (Test-Path $p30) {
        Write-Host "[OK] Android SDK Platform 30 (android.jar) found." -ForegroundColor Green
    } else {
        $ok = $false
        Write-Host "[FAIL] Missing platforms;android-30 (CarDesk compileSdk = 30)." -ForegroundColor Red
        Write-Host "       Fix: Android Studio -> SDK Manager -> Android 11.0 (API 30), or use commandline-tools sdkmanager.bat install `"platforms;android-30`"."
    }
    $bt34 = Join-Path $sdk "build-tools\34.0.0"
    if (Test-Path $bt34) {
        Write-Host "[OK] Build-Tools 34.0.0 found." -ForegroundColor Green
    } else {
        Write-Host "[WARN] build-tools 34.0.0 not found (Gradle may try to download it)." -ForegroundColor Yellow
    }
}

if (-not $ok) { exit 1 }
Write-Host "Environment OK. You can run scripts/build-debug.ps1" -ForegroundColor Green
exit 0
