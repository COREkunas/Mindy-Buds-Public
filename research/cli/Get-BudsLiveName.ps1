# Windows PowerShell 5.1: uncached GATT Device Name read (no rename/write operation).
param([string]$Address='02:00:00:00:00:01',[Parameter(Mandatory)][string]$OutputPath)
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class BudsBufferReader {
 [UnmanagedFunctionPointer(CallingConvention.StdCall)] private delegate int ReadLength(IntPtr self, out uint length);
 [UnmanagedFunctionPointer(CallingConvention.StdCall)] private delegate int ReadAddress(IntPtr self, out IntPtr address);
 public static byte[] Bytes(object buffer) {
  IntPtr unknown=Marshal.GetIUnknownForObject(buffer), ib=IntPtr.Zero, access=IntPtr.Zero;
  try {
   Guid bufferId=new Guid("905a0fe0-bc53-11df-8c49-001e4fc686da");
   Guid accessId=new Guid("905a0fef-bc53-11df-8c49-001e4fc686da");
   Marshal.ThrowExceptionForHR(Marshal.QueryInterface(unknown,ref bufferId,out ib));
   Marshal.ThrowExceptionForHR(Marshal.QueryInterface(unknown,ref accessId,out access));
   var lengthFn=(ReadLength)Marshal.GetDelegateForFunctionPointer(Marshal.ReadIntPtr(Marshal.ReadIntPtr(ib),7*IntPtr.Size),typeof(ReadLength));
   var bytesFn=(ReadAddress)Marshal.GetDelegateForFunctionPointer(Marshal.ReadIntPtr(Marshal.ReadIntPtr(access),3*IntPtr.Size),typeof(ReadAddress));
   uint length;IntPtr address;
   Marshal.ThrowExceptionForHR(lengthFn(ib,out length));
   Marshal.ThrowExceptionForHR(bytesFn(access,out address));
   if(length>512)throw new InvalidOperationException("Unexpected device-name length");
   byte[] bytes=new byte[length];Marshal.Copy(address,bytes,0,bytes.Length);return bytes;
  } finally {if(access!=IntPtr.Zero)Marshal.Release(access);if(ib!=IntPtr.Zero)Marshal.Release(ib);Marshal.Release(unknown);}
 }
}
'@
$null=[Windows.Devices.Bluetooth.BluetoothLEDevice,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]
$null=[Windows.Devices.Bluetooth.BluetoothCacheMode,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]
$null=[Windows.Devices.Bluetooth.GenericAttributeProfile.GattDeviceServicesResult,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]
$null=[Windows.Devices.Bluetooth.GenericAttributeProfile.GattCharacteristicsResult,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]
$null=[Windows.Devices.Bluetooth.GenericAttributeProfile.GattReadResult,Windows.Devices.Bluetooth,ContentType=WindowsRuntime]
$null=[Windows.Storage.Streams.DataReader,Windows.Storage.Streams,ContentType=WindowsRuntime]
$method=[System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
 $_.Name -eq 'AsTask' -and $_.IsGenericMethodDefinition -and $_.GetGenericArguments().Count -eq 1 -and
 $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
} | Select-Object -First 1
function Await($Op,[type]$Type) {
 $task=$method.MakeGenericMethod($Type).Invoke($null,@($Op))
 if(-not $task.Wait(10000)){throw 'WinRT name-read timeout'}
 $task.GetAwaiter().GetResult()
}
$report=[ordered]@{utc=[DateTime]::UtcNow.ToString('o');address=$Address;os_cached_name=$null;live_gatt_name=$null;read_status=$null;error=$null}
$device=$null;$services=@()
try {
 $numeric=[Convert]::ToUInt64($Address.Replace(':',''),16)
 $device=Await ([Windows.Devices.Bluetooth.BluetoothLEDevice]::FromBluetoothAddressAsync($numeric)) ([Windows.Devices.Bluetooth.BluetoothLEDevice])
 if($null -eq $device){throw 'No BLE device object'}
 $report.os_cached_name=$device.Name
 $result=Await ($device.GetGattServicesForUuidAsync([guid]'00001800-0000-1000-8000-00805f9b34fb',[Windows.Devices.Bluetooth.BluetoothCacheMode]::Uncached)) ([Windows.Devices.Bluetooth.GenericAttributeProfile.GattDeviceServicesResult])
 $report.service_status=$result.Status.ToString()
 $services=@($result.Services)
 foreach($service in $services) {
  $chars=Await ($service.GetCharacteristicsForUuidAsync([guid]'00002a00-0000-1000-8000-00805f9b34fb',[Windows.Devices.Bluetooth.BluetoothCacheMode]::Uncached)) ([Windows.Devices.Bluetooth.GenericAttributeProfile.GattCharacteristicsResult])
  $report.characteristic_status=$chars.Status.ToString()
  foreach($characteristic in $chars.Characteristics) {
   $read=Await ($characteristic.ReadValueAsync([Windows.Devices.Bluetooth.BluetoothCacheMode]::Uncached)) ([Windows.Devices.Bluetooth.GenericAttributeProfile.GattReadResult])
   $report.read_status=$read.Status.ToString()
   if($read.Status.ToString() -eq 'Success') {
    $bytes=[BudsBufferReader]::Bytes($read.Value)
    $report.live_gatt_name=[Text.Encoding]::UTF8.GetString($bytes)
   }
  }
 }
} catch {$report.error=$_.Exception.Message}
finally {
 foreach($service in $services){$service.Dispose()}
 if($null -ne $device){$device.Dispose()}
}
$report | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $OutputPath -Encoding UTF8
$report | ConvertTo-Json -Depth 5
