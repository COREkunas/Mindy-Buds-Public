[CmdletBinding()]
param(
    [ValidateRange(10,20)][int]$DurationSeconds=12,
    [string]$DeviceName="Headset (2- Demo's Buds4 Pro)"
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
if($DeviceName -ne "Headset (2- Demo's Buds4 Pro)") { throw 'This experiment is pinned to the observed Buds input, not the PC default microphone.' }
$run=Join-Path $PSScriptRoot ('..\audio-state-probe\audio-test-'+(Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
$null=New-Item -ItemType Directory -Path $run
$run=(Resolve-Path -LiteralPath $run).Path
$summary=[ordered]@{started_utc=[DateTime]::UtcNow.ToString('o');device=$DeviceName;duration_requested_seconds=$DurationSeconds;
    source='Windows DirectShow Buds microphone endpoint';diagnostic_pcm_export=$false;purpose='Activate voice audio and observe R005 static SCO state';
    ffmpeg_exit_code=$null;error=$null;states=@();output=$run}
$psi=[Diagnostics.ProcessStartInfo]::new()
$psi.FileName=(Get-Command ffmpeg -ErrorAction Stop).Source
$psi.UseShellExecute=$false
$psi.CreateNoWindow=$true
$psi.RedirectStandardOutput=$true
$psi.RedirectStandardError=$true
$wave=Join-Path $run 'buds-microphone-12s.wav'
foreach($arg in @('-hide_banner','-nostdin','-n','-f','dshow','-audio_buffer_size','100','-i',('audio='+$DeviceName),'-t',[string]$DurationSeconds,'-c:a','pcm_s16le','-ar','16000','-ac','1',$wave)) {$psi.ArgumentList.Add($arg)}
$process=[Diagnostics.Process]::new();$process.StartInfo=$psi
$started=$false
try {
    $started=$process.Start()
    if(-not $started){throw 'FFmpeg did not start'}
    $stdout=$process.StandardOutput.ReadToEndAsync()
    $stderr=$process.StandardError.ReadToEndAsync()
    $timer=[Diagnostics.Stopwatch]::StartNew()
    Start-Sleep -Milliseconds 1500
    for($i=1;$i -le 2;$i++) {
        if($process.HasExited){break}
        $capture=Join-Path $run ('during-'+$i+'-smep.json')
        & (Join-Path $PSScriptRoot 'Get-BudsDashboardName.ps1') -OutputPath $capture
        $summary.states+=@{path=$capture;elapsed_ms=$timer.ElapsedMilliseconds;recorder_running=(-not $process.HasExited)}
        if($i -eq 1){Start-Sleep -Milliseconds 1500}
    }
    if(-not $process.WaitForExit(20000)) {throw 'Capture exceeded bounded wall-clock budget'}
    $summary.ffmpeg_exit_code=$process.ExitCode
    [IO.File]::WriteAllText((Join-Path $run 'ffmpeg.stdout.txt'),$stdout.GetAwaiter().GetResult())
    [IO.File]::WriteAllText((Join-Path $run 'ffmpeg.stderr.txt'),$stderr.GetAwaiter().GetResult())
    if($process.ExitCode -ne 0){throw ('FFmpeg capture failed: '+$process.ExitCode)}
    Start-Sleep -Milliseconds 1000
    & (Join-Path $PSScriptRoot 'Get-BudsDashboardName.ps1') -OutputPath (Join-Path $run 'after-smep.json')
    $summary.wave_file=$wave
} catch {
    $summary.error=$_.Exception.Message
} finally {
    if($started -and -not $process.HasExited){$process.Kill();$null=$process.WaitForExit(5000)}
    if($started) {
        [IO.File]::WriteAllText((Join-Path $run 'ffmpeg.stdout.txt'),$stdout.GetAwaiter().GetResult())
        [IO.File]::WriteAllText((Join-Path $run 'ffmpeg.stderr.txt'),$stderr.GetAwaiter().GetResult())
        $summary.ffmpeg_exit_code=$process.ExitCode
    }
    $process.Dispose()
    $summary.ended_utc=[DateTime]::UtcNow.ToString('o')
    $summary | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $run 'summary.json') -Encoding utf8
}
$summary | ConvertTo-Json -Depth 5
if($summary.error){exit 1}
