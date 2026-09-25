# Push spike fixtures to a connected device/emulator.
# Usage: .\push-fixtures.ps1
$ErrorActionPreference = "Stop"
$adb = "C:\Android\Sdk\platform-tools\adb.exe"
$fixtures = Join-Path $PSScriptRoot "..\fixtures"

& $adb get-state | Out-Null
& $adb shell mkdir -p /sdcard/Download/readflow-fixtures | Out-Null
Get-ChildItem $fixtures -File | ForEach-Object {
    Write-Host "Pushing $($_.Name)..."
    & $adb push $_.FullName /sdcard/Download/readflow-fixtures/
}
Write-Host "Done. Fixtures are in /sdcard/Download/readflow-fixtures/"
