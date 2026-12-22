param([ValidateSet('emulator-5588')][string]$Serial='emulator-5588')
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$workspacePath=Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$adbPath=Join-Path $env:LOCALAPPDATA 'Android/Sdk/platform-tools/adb.exe'
function Invoke-EmulatorAdb([string[]]$Arguments){
    $output=& $adbPath -s $Serial @Arguments 2>&1
    if($LASTEXITCODE -ne 0){throw ($output | Out-String)}
    return ($output | Out-String)
}
if((Invoke-EmulatorAdb @('shell','getprop','ro.kernel.qemu')).Trim() -ne '1'){throw 'Only the isolated emulator may be tested'}
if((Invoke-EmulatorAdb @('shell','getprop','sys.boot_completed')).Trim() -ne '1'){throw 'Emulator is not ready'}
$runFolder=Join-Path $workspacePath ('research/call-audio/overnight-20261112/android-emulator/run-'+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $runFolder | Out-Null
$apk=Join-Path $workspacePath 'apps/releases/MindyBuds-0.2.11-dev.apk'
Invoke-EmulatorAdb @('install','-r',$apk) | Set-Content (Join-Path $runFolder 'install.txt')
Invoke-EmulatorAdb @('shell','dumpsys','package','lt.mindylab.buds') | Set-Content (Join-Path $runFolder 'package.txt')
$remoteBase='/sdcard/Android/data/lt.mindylab.buds/files/capture-input'
Invoke-EmulatorAdb @('shell','mkdir','-p',$remoteBase) | Out-Null
# ADB owns this synthetic fixture directory. Grant traversal to the app UID;
# its Android/data parent remains app-scoped. No production directory is touched.
Invoke-EmulatorAdb @('shell','chmod','777',$remoteBase) | Out-Null
$pcReport=Get-Content -LiteralPath (Join-Path $workspacePath 'research/call-audio/overnight-20261112/packaged-receiver-verification.json') -Raw | ConvertFrom-Json
$results=@()
foreach($profile in @('R011','R012','R013','R014','R015')){
    $input=Join-Path $workspacePath ('research/call-audio/'+$profile.ToLowerInvariant()+'/synthetic-native-path.bca')
    Invoke-EmulatorAdb @('push',$input,"$remoteBase/$profile.bca") | Out-Null
    $output=Invoke-EmulatorAdb @('shell','am','instrument','-w','-r','-e','operation','convert-bca','-e','input',"$profile.bca",'lt.mindylab.buds/.ProbeInstrumentation')
    $output | Set-Content (Join-Path $runFolder "$profile.txt")
    if($output -notmatch 'INSTRUMENTATION_CODE: -1'){throw "Android conversion rejected $profile"}
    $match=[regex]::Match($output,'INSTRUMENTATION_RESULT: wav=(/storage/emulated/0/Android/data/lt\.mindylab\.buds/files/call-audio/[0-9a-f-]{36}/call\.wav)')
    if(-not $match.Success){throw "No Android WAV for $profile"}
    $remote=$match.Groups[1].Value;$parent=$remote.Substring(0,$remote.LastIndexOf('/'))
    $destination=Join-Path $runFolder $profile
    Invoke-EmulatorAdb @('pull',$parent,$destination) | Out-Null
    $hash=(Get-FileHash -LiteralPath (Join-Path $destination 'call.wav') -Algorithm SHA256).Hash.ToLowerInvariant()
    $reference=@($pcReport.results | Where-Object profile -eq $profile)
    if($reference.Count -ne 1 -or $hash -ne $reference[0].sha256){throw "Android/Windows WAV mismatch $profile"}
    $results+=@{profile=$profile;wav_sha256=$hash;bit_exact_to_packaged_windows=$true;folder=$destination}
}
$report=@{serial=$Serial;api=(Invoke-EmulatorAdb @('shell','getprop','ro.build.version.sdk')).Trim();apk_sha256=(Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant();
    physical_phone_accessed=$false;earbuds_accessed=$false;audio_recorded=$false;input='Existing synthetic compiled-ARM fixtures';results=$results}
$report | ConvertTo-Json -Depth 5 | Set-Content (Join-Path $workspacePath 'research/call-audio/overnight-20261112/android-emulator-verification.json') -Encoding utf8
$report | ConvertTo-Json -Depth 5
