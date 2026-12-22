[CmdletBinding()]
param([ValidateRange(1,25)][int]$DurationSeconds=10,[switch]$RaiseZeroMicrophoneLevel)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
Add-Type -Path (Join-Path $PSScriptRoot 'BudsCoreAudio.cs')
$run=Join-Path $PSScriptRoot ('..\audio-state-probe\wasapi-test-'+(Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
$null=New-Item -ItemType Directory -Path $run
$run=(Resolve-Path -LiteralPath $run).Path
$summary=[ordered]@{started_utc=[DateTime]::UtcNow.ToString('o');source='Exact Buds WASAPI capture endpoint, shared-engine mix format';diagnostic_pcm_export=$false;requested_seconds=$DurationSeconds;output=$run;error=$null}
$endpoint=$null
try {
    $endpoint=[BudsResearch.BudsCoreAudio]::new()
    $summary.endpoint_before=$endpoint.Info
    if($endpoint.Info.Muted){throw 'Buds input is muted; capture not started'}
    $summary.zero_input_volume_temporarily_raised=$false
    if($RaiseZeroMicrophoneLevel){$summary.zero_input_volume_temporarily_raised=$endpoint.RaiseZeroInputLevelForTest()}
    $summary.input_level_during_test=$endpoint.GetInputLevel()
    $summary.wave_file=Join-Path $run 'buds-native.wav'
    $endpoint.Start($summary.wave_file)
    $summary.capture_started_utc=[DateTime]::UtcNow.ToString('o')
    Write-Output ('CAPTURE STARTED: '+$DurationSeconds+' seconds, native Buds WASAPI format.')
    $endpoint.CaptureForMilliseconds($DurationSeconds*1000)
    $summary.metrics=@{frames=$endpoint.Frames;data_bytes=$endpoint.DataBytes;packets=$endpoint.Packets;silent_frames=$endpoint.SilentFrames;discontinuities=$endpoint.Discontinuities;discontinuities_after_first=$endpoint.DiscontinuitiesAfterFirst;position_gaps=$endpoint.PositionGaps;timestamp_errors=$endpoint.TimestampErrors}
} catch {$summary.error=$_.Exception.Message}
finally {
    if($null -ne $endpoint){
        try {$endpoint.RestoreTestInputLevel();$summary.input_level_restored=$endpoint.GetInputLevel()}
        catch {$summary.restore_error=$_.Exception.Message}
        finally {$endpoint.Dispose()}
    }
    $summary.ended_utc=[DateTime]::UtcNow.ToString('o')
    $summary|ConvertTo-Json -Depth 6|Set-Content -LiteralPath (Join-Path $run 'summary.json') -Encoding utf8
}
$summary|ConvertTo-Json -Depth 6
if($summary.error){exit 1}
