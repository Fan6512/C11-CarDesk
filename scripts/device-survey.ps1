# ASCII-only script (UTF-8 safe on Windows PowerShell 5.1).
# Read-only device survey via ADB. Does NOT modify settings, packages or system state.
param(
    [string]$Adb = "adb",
    [string]$Serial = ""
)

$ErrorActionPreference = "Continue"
$base = @()
if ($Serial) { $base += @("-s", $Serial) }

function Run-Shell([string]$cmd) {
    Write-Host ("`n$ adb {0} shell {1}" -f $(if ($Serial) { "-s $Serial" } else { "" }), $cmd) -ForegroundColor DarkGray
    & $Adb @base shell $cmd 2>&1
}

Write-Host "=== Device connectivity ==="
& $Adb @base get-state

Write-Host "`n=== Build / Android version ==="
Run-Shell "getprop ro.build.version.release; getprop ro.build.version.sdk; getprop ro.product.model"

Write-Host "`n=== Default HOME launcher ==="
Run-Shell "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"

Write-Host "`n=== Relevant packages (installed path & version) ==="
Run-Shell "pm path com.cardesk.launcher; pm path com.cardesk.leapmotor; pm path com.c11.privilege; pm path com.autonavi.amapauto; dumpsys package com.autonavi.amapauto | grep -E 'versionName|versionCode' | head -4"

Write-Host "`n=== Map apps installed (AMAP / Baidu / Tencent candidates) ==="
Run-Shell "pm list packages | grep -E 'autonavi|baidu|tencent'"

Write-Host "`n=== Powertrain clues (REEV-only global keys; read-only) ==="
Run-Shell "settings get global strCar1609; settings get global strCar1621"

Write-Host "`n=== Display list (identify instrument physical display) ==="
Run-Shell "dumpsys display | grep -E 'DisplayDeviceInfo|uniqueId|density|state=' | head -40"

Write-Host "`n=== Window policy_control (current navigation/status bar hiding) ==="
Run-Shell "settings get global policy_control"

Write-Host "`n=== C11Privilege /info (via local loopback curl if present) ==="
Run-Shell "curl -s --max-time 2 http://127.0.0.1:8092/api/info || toybox nc -w 2 127.0.0.1 8092 </dev/null"

Write-Host "`nDone. Save this output to calibrate displayId, HOME package, installed map brands and powertrain signals before coding."
