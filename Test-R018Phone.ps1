param([string]$Replay)
$ErrorActionPreference='Stop'
if ($Replay) {
    $folder=(Resolve-Path -LiteralPath $Replay).Path
} else {
    $adb=Join-Path $PSScriptRoot 'android-tools\platform-tools\adb.exe'
    $phone='YOUR_PHONE_SERIAL'
    if ((& $adb -s $phone get-state) -ne 'device') { throw 'Phone unavailable' }
    $log=& $adb -s $phone shell am instrument -w -r -e operation prepare-r018 -e address 02:00:00:00:00:01 lt.mindylab.buds/.ProbeInstrumentation
    $log | Out-Host
    $match=[regex]::Match(($log -join "`n"),'session_directory=(/storage/emulated/0/Android/data/lt\.mindylab\.buds/files/call-audio/[0-9a-f-]{36})')
    if (!$match.Success) { throw 'No diagnostic session returned' }
    $source=$match.Groups[1].Value
    $folder=Join-Path $PSScriptRoot ('checks\'+(Split-Path $source -Leaf))
    New-Item -ItemType Directory -Path $folder | Out-Null
    foreach($name in 'result.json','wire.tx.bin','wire.rx.bin','wire.events.jsonl'){
        & $adb -s $phone pull "$source/$name" $folder
        if ($LASTEXITCODE) {throw "Cannot retrieve $name"}
    }
}
$result=Get-Content (Join-Path $folder result.json) -Raw | ConvertFrom-Json
if (!$result.caps_only -or $result.wav) {throw 'Expected diagnostic session only'}
$tx=[IO.File]::ReadAllBytes((Join-Path $folder wire.tx.bin))
$start=$null
$end=$null
$times=@()
foreach($event in (Get-Content (Join-Path $folder wire.events.jsonl) | ConvertFrom-Json)){
    if ($event.direction -eq 'tx'){
        if ($null -ne $start -and $end) {$times+=[math]::Round(($end-$start)/1e6,2)}
        $command=[BitConverter]::ToUInt16($tx,($event.offset+5))
        if ($command -eq 0x7f34 -and $event.bytes -eq 11 -and $tx[$event.offset+7] -eq 80) {} elseif ($event.bytes -ne 10 -or $command -notin 0x7f30,0x7f35){throw 'Unexpected request'}
        $start=$null
        $end=$null
        if ($command -eq 0x7f35) {$start=$event.elapsed_ns}
    } else {$end=$event.elapsed_ns}
}
if ($null -ne $start -and $end) {$times+=[math]::Round(($end-$start)/1e6,2)}
[pscustomobject]@{Profile=$result.profile; ProbeDurationsMs=$times -join ', '; Status=$result.status; Folder=$folder} | Format-List
if ($result.phase -ne 'reserve_complete' -or $result.reserved_free_bytes -lt 0 -or $result.profile -ne 'R018' -or !$result.caps_verified -or $times.Count -ne 3){throw 'R018 preflight incomplete'}
