param([Parameter(Mandatory)][string]$Address)
$ErrorActionPreference='Stop'
if (-not ('BudsResearch.BluetoothInventory' -as [type])) { Add-Type -Path (Join-Path $PSScriptRoot 'BudsTransport.cs') }
$device=[BudsResearch.BluetoothInventory]::Get($Address)
[pscustomobject]@{
    utc=[DateTime]::UtcNow.ToString('o')
    name=$device.Name
    classic_api_connected=[bool]$device.Connected
    remembered=[bool]$device.Remembered
    authenticated=[bool]$device.Authenticated
    last_seen_system_time=('{0:D4}-{1:D2}-{2:D2}T{3:D2}:{4:D2}:{5:D2}' -f $device.LastSeen.Year,$device.LastSeen.Month,$device.LastSeen.Day,$device.LastSeen.Hour,$device.LastSeen.Minute,$device.LastSeen.Second)
    scope='Classic Win32 API; do not interpret as the state of every audio or LE profile'
    source='BluetoothGetDeviceInfo on local radio'
} | ConvertTo-Json
