[CmdletBinding()]
param([ValidateSet('02:00:00:00:00:01','02:00:00:00:00:02')][string]$Address='02:00:00:00:00:01',
      [Parameter(Mandatory)][string]$OutputPath)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
if(-not ('BudsResearch.Rfcomm' -as [type])){Add-Type -Path (Join-Path $PSScriptRoot 'BudsTransport.cs')}
$link=[BudsResearch.Rfcomm]::new($true)
$inbox=[Collections.Generic.Queue[BudsResearch.Frame]]::new()
$report=[ordered]@{utc=[DateTime]::UtcNow.ToString('o');address=$Address;profile=$null;capabilities_verified=$false;timer_verified=$false;transport_probe_verified=$false;capture_started=$false;error=$null;replies=@()}
function Read-Property([ushort]$Property,[switch]$ReceiveOnly) {
    if(-not $ReceiveOnly){$null=$link.SendSmepRead($Property)}
    $timer=[Diagnostics.Stopwatch]::StartNew()
    while($timer.ElapsedMilliseconds -lt 5000){
        if(-not $inbox.Count){foreach($item in $link.Read(200)){$inbox.Enqueue($item)}}
        if(-not $inbox.Count){continue}
        $frame=$inbox.Dequeue();$p=$frame.Payload
        if($frame.Id -ne 1 -or $p.Length -lt 3 -or $p[0] -ne 0x44 -or [BitConverter]::ToUInt16($p,1) -ne $Property){continue}
        if($frame.Fragment -or $p.Length -lt 17 -or $p[4] -notin @(1,2) -or [BitConverter]::ToUInt16($p,13) -ne $p.Length-17){throw 'Invalid capture response envelope'}
        if($p[3] -eq 6 -and $p.Length -eq 25){throw ('Native send rejected: code={0}, replyBytes={1}' -f [BitConverter]::ToInt32($p,17),[BitConverter]::ToUInt32($p,21))}
        if($p[3] -ne 0){throw ('Capture status: '+$p[3])}
        return $frame
    }
    throw ('No capture reply in 5 seconds: '+$Property)
}
function Read-Caps {
    $frame=Read-Property 0x7f30;$p=$frame.Payload
    if($p.Length -ne 41 -or [BitConverter]::ToUInt32($p,5) -ne 0 -or [BitConverter]::ToUInt32($p,9) -ne 0 -or [BitConverter]::ToUInt16($p,15) -ne 0){throw 'Invalid CAPS response'}
    $magic=[BitConverter]::ToUInt32($p,17)
    $profile=switch($magic){0x38303052 {'R008'};0x39303052 {'R009'};0x30313052 {'R010'};0x31313052 {'R011'};0x32313052 {'R012'};0x33313052 {'R013'};0x34313052 {'R014'};0x35313052 {'R015'};0x36313052 {'R016'};0x37313052 {'R017'};0x38313052 {'R018'};default {throw 'Unknown capture profile'}}
    $version=if($profile -in @('R008','R009')){1}else{2};if($p[4] -ne $version){throw 'Profile/protocol version mismatch'}
    return [pscustomobject]@{profile=$profile;clock_ms=[BitConverter]::ToUInt32($p,21);heap_free_bytes=[BitConverter]::ToUInt32($p,25);context_bytes=[BitConverter]::ToUInt32($p,29);max_seconds=[BitConverter]::ToUInt32($p,33);heap_headroom_bytes=[BitConverter]::ToUInt32($p,37);raw_hex=[Convert]::ToHexString($frame.Raw)}
}
try{
    $link.Connect($Address,10000)
    $a=Read-Caps
    $clock=[Diagnostics.Stopwatch]::StartNew()
    Start-Sleep -Milliseconds 750
    $b=Read-Caps
    $hostMs=$clock.Elapsed.TotalMilliseconds
    $deviceMs=([long]$b.clock_ms-[long]$a.clock_ms+4294967296L)%4294967296L
    $report.replies=@($a,$b);$report.profile=$b.profile
    $report.host_delta_ms=$hostMs;$report.device_delta_ms=$deviceMs
    $expectedContext=@{R008=5876;R009=5428;R010=8560;R011=9544;R012=11832;R013=9528;R014=12080;R015=11840;R016=11840;R017=13488;R018=12492}[$b.profile]
    $expectedSeconds=if($b.profile -eq 'R014'){2}else{5}
    if($a.profile -ne $b.profile -or $b.context_bytes -ne $expectedContext -or $b.max_seconds -ne $expectedSeconds -or $b.heap_headroom_bytes -ne 12288){throw 'Unexpected capture memory/duration contract'}
    $report.capabilities_verified=$true
    if($hostMs -gt 2500 -or $deviceMs -lt $hostMs*0.75 -or $deviceMs -gt $hostMs*1.25){throw 'Hardware timer advance does not match host time'}
    $report.timer_verified=$true
    $report.heap_can_fit_now=($b.heap_free_bytes -ge $b.context_bytes+$b.heap_headroom_bytes+32)
    if($b.profile -in @('R009','R010','R011','R012','R013','R015','R016','R017','R018')){
        $count=if($b.profile -eq 'R009'){1}elseif($b.profile -eq 'R018'){6}else{8};$version=if($count -gt 1){2}else{1}
        $rounds=if($b.profile -in @('R011','R012','R013','R015','R016','R017','R018')){3}else{1};$maximum=@{R009=150;R010=150;R011=340;R012=480;R013=500;R015=480;R016=480;R017=480;R018=360}[$b.profile]
        $probeFrames=@();$roundReports=@()
        for($round=0;$round -lt $rounds;$round++){
        $roundFrames=@();$burst=[Diagnostics.Stopwatch]::StartNew()
        for($k=0;$k -lt $count;$k++){
            $probe=Read-Property 0x7f35 -ReceiveOnly:($k -gt 0);$p=$probe.Payload
            if($p.Length -ne 497 -or $p[4] -ne $version -or [BitConverter]::ToUInt32($p,5) -ne 0 -or [BitConverter]::ToUInt32($p,9) -ne 0 -or [BitConverter]::ToUInt16($p,15) -ne 0){throw 'Invalid 496-byte transport probe'}
            for($i=0;$i -lt 480;$i++){
                $expected=if($i -eq 0){0x5a}elseif($i -eq 479){0xa5}else{0}
                if($p[17+$i] -ne $expected){throw 'Transport probe contents changed'}
            }
            $probeFrames += [Convert]::ToHexString($probe.Raw);$roundFrames += [Convert]::ToHexString($probe.Raw)
        }
        $roundReports += @{elapsed_ms=$burst.Elapsed.TotalMilliseconds;raw_frames=$roundFrames}
        }
        $report.transport_probe_rounds=$roundReports
        $report.transport_probe_verified=$true
        $report.transport_probe_raw_hex=$probeFrames[0]
        $report.transport_probe_frames=$probeFrames
        $report.burst_probe_elapsed_ms=($roundReports | Measure-Object -Property elapsed_ms -Maximum).Maximum
        $report.burst_rate_check_passed=($count -eq 1 -or $report.burst_probe_elapsed_ms -le $maximum)
        if($b.profile -in @('R009','R010','R011')){
        $diag=Read-Property 0x7f34;$p=$diag.Payload
        $magic=if($b.profile -eq 'R011'){0x31313052}elseif($count -eq 8){0x30313052}else{0x39303052}
        if($p.Length -ne 41 -or $p[4] -ne $version -or [BitConverter]::ToUInt32($p,17) -ne $magic){throw 'Invalid send diagnostic'}
        $report.send_diagnostic=@{context_flags=[BitConverter]::ToUInt32($p,21);last_reply_bytes=[BitConverter]::ToUInt32($p,25);last_result=[BitConverter]::ToInt32($p,29);failures=[BitConverter]::ToUInt32($p,33);calls=[BitConverter]::ToUInt32($p,37)}
        }
    }
}catch{$report.error=$_.Exception.Message}
finally{
    $link.Dispose()
    $report | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $OutputPath -Encoding utf8
}
$report | ConvertTo-Json -Depth 6
if($report.error){exit 1}
