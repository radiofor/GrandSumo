<#
.SYNOPSIS
    Starts a local HTTP server on port 8765 serving data/release/ so the Android Emulator
    (via http://10.0.2.2:8765) or a phone on the same Wi-Fi can download sumo_release.db.gz,
    images_pack.zip, manifest.json, and patches/*.json.gz at LAN speed.
#>
param([int]$Port = 8765)

Set-Location $PSScriptRoot
$lanIp = (Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.InterfaceAlias -notmatch "Loopback|vEthernet|WSL" -and $_.IPAddress -notlike "169.254.*" } | Select-Object -First 1).IPAddress
Write-Host "=========================================================="
Write-Host " GrandSumo Local Release Server (data\release)"
Write-Host "  Android Emulator URL : http://10.0.2.2:$Port"
if ($lanIp) {
    Write-Host "  Same Wi-Fi Phone URL : http://${lanIp}:$Port"
}
Write-Host "  Press Ctrl+C to stop."
Write-Host "=========================================================="
python -m http.server $Port --bind 0.0.0.0 --directory data\release
