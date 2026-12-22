# Run in Windows PowerShell 5.1 for built-in WinRT projections.
param([Parameter(Mandatory)][string]$Address, [switch]$QueryRfcomm)
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
$null=[Windows.Devices.Bluetooth.BluetoothDevice,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]
$null=[Windows.Devices.Bluetooth.BluetoothLEDevice,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]
$null=[Windows.Devices.Bluetooth.Rfcomm.RfcommServiceId,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]
$null=[Windows.Devices.Bluetooth.Rfcomm.RfcommDeviceServicesResult,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]
$null=[Windows.Devices.Bluetooth.BluetoothCacheMode,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]
$taskMethod=[System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.IsGenericMethodDefinition -and $_.GetGenericArguments().Count -eq 1 -and
    $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
} | Select-Object -First 1
function Await-Operation($Operation,[type]$ResultType) {
    $task=$taskMethod.MakeGenericMethod($ResultType).Invoke($null,@($Operation))
    if (-not $task.Wait(10000)) { throw 'WinRT query timeout' }
    return $task.GetAwaiter().GetResult()
}
$numeric=[Convert]::ToUInt64($Address.Replace(':',''),16)
$report=[ordered]@{utc=[DateTime]::UtcNow.ToString('o');classic=$null;le=$null}
foreach($kind in @('classic','le')) {
    $device=$null
    try {
        if($kind -eq 'classic') {
            $device=Await-Operation ([Windows.Devices.Bluetooth.BluetoothDevice]::FromBluetoothAddressAsync($numeric)) ([Windows.Devices.Bluetooth.BluetoothDevice])
        } else {
            $device=Await-Operation ([Windows.Devices.Bluetooth.BluetoothLEDevice]::FromBluetoothAddressAsync($numeric)) ([Windows.Devices.Bluetooth.BluetoothLEDevice])
        }
        if($null -eq $device) { $report[$kind]=@{available=$false}; continue }
        $report[$kind]=@{available=$true;name=$device.Name;connection_status=$device.ConnectionStatus.ToString();paired=$device.DeviceInformation.Pairing.IsPaired}
        if($kind -eq 'classic' -and $QueryRfcomm) {
            $serviceId=[Windows.Devices.Bluetooth.Rfcomm.RfcommServiceId]::FromUuid([Guid]'2e73a4ad-332d-41fc-90e2-16bef06523f2')
            $services=Await-Operation ($device.GetRfcommServicesForIdAsync($serviceId,[Windows.Devices.Bluetooth.BluetoothCacheMode]::Uncached)) ([Windows.Devices.Bluetooth.Rfcomm.RfcommDeviceServicesResult])
            $report.rfcomm=@{error=$services.Error.ToString();services=@($services.Services | ForEach-Object { @{host=$_.ConnectionHostName.RawName;port=$_.ConnectionServiceName;service=$_.ServiceId.Uuid.ToString()} })}
            foreach($service in $services.Services) { $service.Dispose() }
        }
    } catch { $report[$kind]=@{error=$_.Exception.Message} }
    finally { if($null -ne $device) { $device.Dispose() } }
}
$report | ConvertTo-Json -Depth 5
