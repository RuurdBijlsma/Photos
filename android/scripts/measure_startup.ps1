param(
    [int]$Samples = 10,
    [switch]$Build
)

if ($Build) {
    Push-Location (Split-Path $PSScriptRoot -Parent)
    & .\gradlew :app:assembleBenchmark --console=plain -q
    adb install -r -t -d app\build\outputs\apk\benchmark\app-benchmark.apk
    Pop-Location
}

# Cold-start TTID/TTFD measurement on the installed app, mirroring the docs' `am start -W` loop.
# Usage: .\measure_startup.ps1 [-Samples 10] [-Build]

$pkg = "dev.ruurd.photos"
$activity = "dev.ruurd.photos/.MainActivity"

function Invoke-ColdStart {
    adb shell am force-stop $pkg | Out-Null
    Start-Sleep -Milliseconds 400
    adb logcat -c | Out-Null
    adb shell am start -W -n $activity | Out-Null
    Start-Sleep -Milliseconds 1200
    $log = adb logcat -d -s ActivityTaskManager | Out-String
    $displayed = [regex]::Match($log, 'Displayed ' + [regex]::Escape($pkg) + '[^\r\n]*\+(\d+)ms')
    $fully = [regex]::Match($log, 'Fully drawn ' + [regex]::Escape($pkg) + '[^\r\n]*\+(\d+)ms')
    [pscustomobject]@{
        Displayed = if ($displayed.Success) { [int]$displayed.Groups[1].Value } else { $null }
        FullyDrawn = if ($fully.Success) { [int]$fully.Groups[1].Value } else { $null }
    }
}

# warmup
Invoke-ColdStart | Out-Null

$rows = @()
for ($i = 0; $i -lt $Samples; $i++) {
    $rows += Invoke-ColdStart
}

$displayed = $rows | Where-Object { $_.Displayed } | ForEach-Object { $_.Displayed }
$fully = $rows | Where-Object { $_.FullyDrawn } | ForEach-Object { $_.FullyDrawn }

function Stats($values) {
    if (-not $values) { return "n/a" }
    $sorted = $values | Sort-Object
    [pscustomobject]@{
        n = $sorted.Count
        min = $sorted[0]
        median = $sorted[[int][math]::Floor(($sorted.Count - 1) / 2)]
        max = $sorted[$sorted.Count - 1]
    }
}

Write-Output "TTID (Displayed): $($displayed -join ', ')"
Write-Output "TTFD (Fully drawn): $($fully -join ', ')"
Write-Output "TTID stats: $((Stats $displayed) | Out-String)"
Write-Output "TTFD stats: $((Stats $fully) | Out-String)"
