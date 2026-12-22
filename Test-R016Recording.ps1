[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$WavFolder,
    [ValidateRange(0,14400)][double]$ExpectedSeconds=0,
    [ValidateRange(0,5)][double]$ToleranceSeconds=0.25
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
$report=Get-Content -Raw -LiteralPath (Join-Path $WavFolder 'capture.json') | ConvertFrom-Json
$name=if($report.partial){'call-partial.wav'}else{'call.wav'}
$file=Get-Item -LiteralPath (Join-Path $WavFolder $name)
if ((Get-FileHash -LiteralPath $file.FullName).Hash -ne $report.wavSha256 -or
    $file.Length -ne (44+4*$report.frames)) {throw 'Stereo WAV integrity check failed.'}
if ($report.channels.Count -ne 2) {throw 'Expected two channels.'}
$problems=@()
foreach($side in 'local','remote'){
    $rows=@($report.channels | Where-Object direction -eq $side)
    if ($rows.Count -ne 1) {throw "Missing or duplicate $side channel."}
    $c=$rows[0]
    if ($c.sourceRateHz -ne 8000 -or $c.sourceCodec -ne 'BCA_ADPCM_3BIT_HALF_SLOPE_8KHZ') {
        throw 'Codec differs from R015 baseline.'
    }
    $mono=Get-Item -LiteralPath (Join-Path $WavFolder "$side.wav")
    if ($mono.Length -ne 44+2*$c.totalSamples) {throw "Unexpected $side WAV size."}
    $seconds=$c.receivedSamples/8000.0
    if ($c.receivedSamples -ne $c.totalSamples -or $c.missingPackets -or $c.deviceDroppedSamples -or
        $c.transportMissingSamples -or $c.silenceForMissingSamples) {$problems+="$side gaps"}
    if ($ExpectedSeconds -and [math]::Abs($seconds-$ExpectedSeconds) -gt $ToleranceSeconds) {
        $problems+="$side duration differs from call"
    }
    [pscustomobject]@{Channel=$side;Seconds=$seconds;DroppedSamples=$c.deviceDroppedSamples;
        LostPackets=$c.missingPackets;TransportLoss=$c.transportMissingSamples;MaxClockDeviationMs=$c.maxClockDeviationUs/1000}
}
if($problems.Count -or $report.partial){throw "Incomplete recording. $($problems -join ', ')"}
if(!$ExpectedSeconds){Write-Warning 'Call boundaries unverified. Compare with the call duration and listen for both opening and closing words.'}
