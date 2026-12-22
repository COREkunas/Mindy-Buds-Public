[CmdletBinding()]
param([ValidateSet('02:00:00:00:00:01','02:00:00:00:00:02')][string]$Address='02:00:00:00:00:01',
      [switch]$CapabilitiesOnly,[ValidateSet('Stream','StoreArm','StoreDownload')][string]$Mode='Stream')
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$adb=Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
$serial='YOUR_PHONE_SERIAL'
$captureRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\call-audio\device-captures'))
$target=Join-Path $captureRoot ((Get-Date -Format 'yyyyMMdd-HHmmss')+'-'+[guid]::NewGuid().ToString('N'))
$null=New-Item -ItemType Directory -Path $target -Force
$log=Join-Path $target 'instrumentation.txt'
$operation=if($CapabilitiesOnly){'caps-r008'}elseif($Mode -eq 'StoreArm'){'store-arm'}elseif($Mode -eq 'StoreDownload'){'store-download'}else{'capture-r008'}
if($CapabilitiesOnly){Write-Output 'Tik CAPS, laikrodžio ir pasirinktam profiliui taikoma transporto patikra. Garso START nesiunčiamas.'}
elseif($Mode -eq 'StoreArm'){Write-Output 'R014 + Mindy Buds 0.2.11: 2 s laikinoje ausinių RAM. Garso paketai dabar nesiunčiami; vėliau naudokite StoreDownload. Perkrovus ausines įrašas dings.'}
elseif($Mode -eq 'StoreDownload'){Write-Output 'Parsisiunčiama ankstesnė R014 RAM sesija su išsaugotu ACK. Naujas START nesiunčiamas.'}
else{Write-Output 'Reikia R011/R012/R013/R015 ir suderinamo imtuvo (naujiems variantams Mindy Buds 0.2.11). Rekomenduojamas jau atsilieptas skambutis per Buds. Laukimo langas 5 minutės; įrašas truks iki 5 s.'}
& $adb -s $serial shell am instrument -w -r -e operation $operation -e address $Address lt.mindylab.buds/.ProbeInstrumentation 2>&1 | Tee-Object -FilePath $log
$instrumentExit=$LASTEXITCODE
$text=Get-Content -LiteralPath $log -Raw
$sessionMatch=[regex]::Match($text,'INSTRUMENTATION_RESULT: session_directory=(/storage/emulated/0/Android/data/lt\.mindylab\.buds/files/call-audio/[0-9a-f-]{36})')
if($sessionMatch.Success){
    & $adb -s $serial pull $sessionMatch.Groups[1].Value $target
    if($LASTEXITCODE -ne 0){throw 'Session exists on phone but transfer to PC failed.'}
}
Write-Output "Bandymo aplankas: $target"
if($instrumentExit -ne 0){throw 'ADB instrumentation failed; inspect the saved log.'}
if($CapabilitiesOnly){
    if($text -notmatch 'INSTRUMENTATION_RESULT: caps_verified=true' -or $text -notmatch 'INSTRUMENTATION_CODE: -1'){throw 'CAPS verification failed; inspect the saved wire and result log.'}
    return
}
if($Mode -eq 'StoreArm'){
    if($text -notmatch 'INSTRUMENTATION_RESULT: stored_armed=true' -or $text -notmatch 'INSTRUMENTATION_CODE: -1'){throw 'RAM arming was not confirmed; do not repeat START. Inspect the retained session and try StoreDownload.'}
    Write-Output 'RAM bandymo laukimo laikas baigtas. Garso buvimą patikrins parsisiuntimas; šis žingsnis WAV dar nesukuria.'
    return
}
$match=[regex]::Match($text,'INSTRUMENTATION_RESULT: wav=(/storage/emulated/0/Android/data/lt\.mindylab\.buds/files/call-audio/[0-9a-f-]{36}/wav/call(?:-partial)?\.wav)')
if(-not $match.Success){throw 'No completed WAV was returned. Available wire and partial data were downloaded; inspect the result log.'}
$remote=$match.Groups[1].Value
$remoteSession=$remote.Substring(0,$remote.LastIndexOf('/wav/'))
if(-not $sessionMatch.Success){
    & $adb -s $serial pull $remoteSession $target
    if($LASTEXITCODE -ne 0){throw 'WAV exists on phone but transfer to PC failed.'}
}
Get-ChildItem -LiteralPath $target -Recurse -Filter '*.wav' | Select-Object FullName,Length
