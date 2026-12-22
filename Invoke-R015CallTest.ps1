[CmdletBinding(DefaultParameterSetName='Review')]
param(
    [Parameter(Mandatory, ParameterSetName='Review')][string]$Review,
    [Parameter(Mandatory, ParameterSetName='Live')][switch]$RecordFiveSeconds
)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest

if ($PSCmdlet.ParameterSetName -eq 'Live') {
    if (!$RecordFiveSeconds) { throw 'Recording was not requested.' }
    $adb=Join-Path $PSScriptRoot 'android-tools\platform-tools\adb.exe'
    $phone='YOUR_PHONE_SERIAL'
    $audio=& $adb -s $phone shell dumpsys audio
    if ($LASTEXITCODE -or !($audio -match 'mMode=2,') -or
        !($audio -match 'mBluetoothHeadsetDevice: .*00:01') -or
        !($audio -match 'mScoAudioState: SCO_STATE_ACTIVE_EXTERNAL')) {
        throw 'No active phone call through the paired Buds. No test started.'
    }
    Write-Host 'Keep the call connected and both speakers talking until the test finishes.'
    # capture-r008 is the legacy operation name for all streaming profiles.
    # Bound route waiting to the minimum supported by the installed app.
    $log=& $adb -s $phone shell am instrument -w -r -e operation capture-r008 -e seconds 10 -e address 02:00:00:00:00:01 lt.mindylab.buds/.ProbeInstrumentation
    $log | Out-Host
    if (($log -join "`n") -notmatch 'session_directory=(/storage/emulated/0/Android/data/lt\.mindylab\.buds/files/call-audio/[0-9a-f-]{36})') {
        throw 'No test folder returned. Check the phone before retrying.'
    }
    $src=$Matches[1]
    $base=Join-Path $PSScriptRoot 'calls'
    New-Item -ItemType Directory -Force -Path $base | Out-Null
    $folder=Join-Path $base (Split-Path $src -Leaf)
    if (Test-Path -LiteralPath $folder) {throw 'Already retrieved this session.'}
    & $adb -s $phone pull $src $base
    if ($LASTEXITCODE) {throw 'Transfer failed. Session remains on phone.'}
    $result=Get-Content -Raw -LiteralPath (Join-Path $folder result.json) | ConvertFrom-Json
    if ($result.phase -ne 'complete' -or $result.profile -ne 'R015') {throw $result.status}
    $Review=Join-Path $folder 'wav'
}

$report=Get-Content -Raw -LiteralPath (Join-Path $Review capture.json) | ConvertFrom-Json
$hash=(Get-FileHash -LiteralPath (Join-Path $Review call.wav) -Algorithm SHA256).Hash
if ($hash -ne $report.wavSha256) {throw 'WAV checksum mismatch.'}
if ($report.channels.Count -ne 2) {throw 'Expected two channels.'}
$pass= !$report.partial
foreach ($side in 'local','remote') {
    $channels=@($report.channels | Where-Object direction -eq $side)
    if ($channels.Count -ne 1) {throw "Missing or duplicate $side channel."}
    $c=$channels[0]
    $target=5*$c.sourceRateHz
    $duration=$c.receivedSamples/$c.sourceRateHz
    $loss=$c.deviceDroppedSamples+$c.transportMissingSamples+$c.missingPackets+$c.silenceForMissingSamples
    Write-Host "$side received $($c.receivedSamples)/$target samples ($duration s), missing packets $($c.missingPackets)"
    if ($loss -ne 0 -or $c.receivedSamples -ne $target -or $c.totalSamples -ne $target) {$pass=$false}
}
if (!$pass) {throw 'Incomplete five-second test. Retain the clip for diagnosis.'}
Write-Host 'Five seconds verified on both channels. Check voice audibility separately.'
if ($PSCmdlet.ParameterSetName -eq 'Live') {
    & node (Join-Path $PSScriptRoot 'make-listening-copy.cjs') $Review
    if ($LASTEXITCODE) {throw 'Original saved. Could not prepare the listening copy.'}
}
