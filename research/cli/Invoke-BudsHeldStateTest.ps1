[CmdletBinding()]
param([ValidateRange(10,25)][int]$DurationSeconds=15,[switch]$RaiseZeroMicrophoneLevel)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
Add-Type -Path (Join-Path $PSScriptRoot 'BudsTransport.cs')
$run=Join-Path $PSScriptRoot ('..\audio-state-probe\held-audio-test-'+(Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
$null=New-Item -ItemType Directory -Path $run
$run=(Resolve-Path -LiteralPath $run).Path
$link=[BudsResearch.Rfcomm]::new($true)
$wire=[IO.File]::Create((Join-Path $run 'all.rx.bin'))
$events=[IO.StreamWriter]::new((Join-Path $run 'events.jsonl'),$false,[Text.UTF8Encoding]::new($false));$events.AutoFlush=$true
$script:replyCount=0
$summary=[ordered]@{started_utc=[DateTime]::UtcNow.ToString('o');source='Windows DirectShow Buds microphone endpoint';diagnostic_pcm_export=$false;
    device="Headset (2- Demo's Buds4 Pro)";requested_seconds=$DurationSeconds;read_connection_preopened=$false;replies=@();transport_error=$null;error=$null;output=$run}
$psi=[Diagnostics.ProcessStartInfo]::new();$psi.FileName=(Get-Command ffmpeg).Source
$psi.UseShellExecute=$false;$psi.CreateNoWindow=$true;$psi.RedirectStandardOutput=$true;$psi.RedirectStandardError=$true
$wave=Join-Path $run 'buds-microphone.wav'
foreach($arg in @('-hide_banner','-nostdin','-n','-f','dshow','-audio_buffer_size','100','-i',('audio='+$summary.device),'-t',[string]$DurationSeconds,'-c:a','pcm_s16le','-ar','16000','-ac','1',$wave)){$psi.ArgumentList.Add($arg)}
$process=[Diagnostics.Process]::new();$process.StartInfo=$psi;$started=$false
$endpoint=$null
function Read-States([int]$TimeoutMs,[string]$Phase) {
    $frames=$link.Read($TimeoutMs)
    if($link.LastRead.Length){$wire.Write($link.LastRead,0,$link.LastRead.Length);$wire.Flush()}
    foreach($frame in $frames) {
        $utc=[DateTime]::UtcNow.ToString('o')
        $events.WriteLine((@{utc=$utc;kind='rx';phase=$Phase;id=[int]$frame.Id;hex=[Convert]::ToHexString($frame.Raw)}|ConvertTo-Json -Compress))
        $p=$frame.Payload
        if($frame.Id -eq 1 -and $p.Length -ge 3 -and $p[0] -eq 68 -and [BitConverter]::ToUInt16($p,1) -eq 0x200) {
            if($frame.Fragment){throw 'Fragmented state reply'}
            $script:replyCount++
            $name='state-{0:D3}.json' -f $script:replyCount
            $path=Join-Path $run $name
            [IO.File]::WriteAllBytes($path+'.rx.bin',$frame.Raw)
            @{utc=$utc;phase=$Phase;connected=$true;raw_frame_saved=$true}|ConvertTo-Json|Set-Content -LiteralPath $path -Encoding utf8
            $summary.replies+=@{utc=$utc;phase=$Phase;path=$path}
        }
    }
}
function Send-State {
    $raw=$link.SendSmepRead(0x200)
    $events.WriteLine((@{utc=[DateTime]::UtcNow.ToString('o');kind='tx';hex=[Convert]::ToHexString($raw)}|ConvertTo-Json -Compress))
}
try {
    $link.Connect('02:00:00:00:00:01',10000)
    $summary.read_connection_preopened=$true
    Send-State
    $pre=[Diagnostics.Stopwatch]::StartNew()
    while($script:replyCount -eq 0 -and $pre.ElapsedMilliseconds -lt 5000){Read-States 250 'before'}
    if($script:replyCount -eq 0){throw 'No baseline state; capture not started'}
    if($RaiseZeroMicrophoneLevel) {
        Add-Type -Path (Join-Path $PSScriptRoot 'BudsCoreAudio.cs')
        $endpoint=[BudsResearch.BudsCoreAudio]::new()
        $summary.endpoint_before=$endpoint.Info
        $summary.zero_input_volume_temporarily_raised=$endpoint.RaiseZeroInputLevelForTest()
    }
    $started=$process.Start();if(-not $started){throw 'FFmpeg did not start'}
    $summary.capture_started_utc=[DateTime]::UtcNow.ToString('o')
    $stdout=$process.StandardOutput.ReadToEndAsync();$stderr=$process.StandardError.ReadToEndAsync()
    Write-Output ('CAPTURE STARTED: '+$DurationSeconds+' seconds, exact Buds endpoint.')
    $timer=[Diagnostics.Stopwatch]::StartNew();$next=1000
    while(-not $process.HasExited -and $timer.ElapsedMilliseconds -lt ($DurationSeconds+10)*1000) {
        if($null -eq $summary.transport_error) {
            try {
                if($timer.ElapsedMilliseconds -ge $next){Send-State;$next=$timer.ElapsedMilliseconds+1000}
                Read-States 100 'during'
            } catch {$summary.transport_error=$_.Exception.Message}
        } else {Start-Sleep -Milliseconds 100}
    }
    if(-not $process.HasExited){throw 'Capture exceeded wall-clock budget'}
    $summary.ffmpeg_exit_code=$process.ExitCode
    if($process.ExitCode -ne 0){throw ('FFmpeg exit '+$process.ExitCode)}
    $summary.wave_file=$wave
    if($null -eq $summary.transport_error) {
        Start-Sleep -Milliseconds 500
        Send-State
        $post=[Diagnostics.Stopwatch]::StartNew();$previous=$script:replyCount
        while($script:replyCount -eq $previous -and $post.ElapsedMilliseconds -lt 3000){Read-States 250 'after'}
    }
} catch {$summary.error=$_.Exception.Message}
finally {
    if($started -and -not $process.HasExited){$process.Kill();$null=$process.WaitForExit(5000)}
    if($started){
        [IO.File]::WriteAllText((Join-Path $run 'ffmpeg.stdout.txt'),$stdout.GetAwaiter().GetResult())
        [IO.File]::WriteAllText((Join-Path $run 'ffmpeg.stderr.txt'),$stderr.GetAwaiter().GetResult())
        $summary.ffmpeg_exit_code=$process.ExitCode
    }
    if($null -ne $endpoint){$endpoint.Dispose()}
    $summary.invalid_frames=$link.Parser.RejectedCandidates
    $link.Dispose();$wire.Dispose();$events.Dispose();$process.Dispose()
    $summary.ended_utc=[DateTime]::UtcNow.ToString('o')
    $summary|ConvertTo-Json -Depth 5|Set-Content -LiteralPath (Join-Path $run 'summary.json') -Encoding utf8
}
$summary|ConvertTo-Json -Depth 5
if($summary.error){exit 1}
