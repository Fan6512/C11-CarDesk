# ASCII-only script (UTF-8 safe on Windows PowerShell 5.1).
# Builds CarDesk debug APK with package com.cardesk.launcher (or -PackageName override).
param(
    [string]$JavaHome = "",
    [string]$PackageName = "com.cardesk.launcher",
    [switch]$Offline
)

$ErrorActionPreference = "Stop"

& powershell -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot "check-env.ps1") -JavaHome $JavaHome
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

# Resolve JAVA_HOME for Gradle child process
if (-not $JavaHome) {
    $envFile = Join-Path $env:ProgramFiles "Eclipse Adoptium"
    $cands = @($env:JAVA_HOME, "C:\Program Files\Java\jdk-17", "C:\Program Files\Java\jdk-21", "C:\Program Files\Eclipse Adoptium\jdk-17", "C:\Program Files\Microsoft\jdk-17")
    foreach ($c in $cands) {
        if (-not $c) { continue }
        $je = Join-Path $c "bin\java.exe"
        if (Test-Path $je) {
            $v = & $je -version 2>&1 | Out-String
            if ($v -match '"1?(\d+)(?:\.|$)') {
                $m = [int]$Matches[1]
                if ($m -ge 17 -and $m -le 21) { $JavaHome = $c; break }
            }
        }
    }
}
$env:JAVA_HOME = $JavaHome
$env:PATH = (Join-Path $JavaHome "bin") + ";" + $env:PATH

$repoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
Set-Location $repoRoot

# Note: keep applicationId inside leapbridge touch whitelist!
# Allowed: com.cardesk.launcher (default), com.cardesk.leapmotor, com.paoda.launcher
if ($PackageName -ne "com.cardesk.launcher" -and $PackageName -ne "com.cardesk.leapmotor") {
    Write-Host ("[WARN] Package '{0}' is NOT in the Amap leapbridge touch whitelist. Embedded touch bridge will throw SecurityException." -f $PackageName) -ForegroundColor Yellow
}

$argsList = @(":app:assembleDebug", "--no-daemon")
if ($PackageName -and $PackageName -ne "com.cardesk.launcher") {
    $argsList += "-PcardeskPackage=$PackageName"
}
if ($Offline) { $argsList += "--offline" }

Write-Host ("Running: gradlew.bat {0}" -f ($argsList -join " "))
& (Join-Path $repoRoot "gradlew.bat") @argsList
exit $LASTEXITCODE
