# Read-only SMEP name query, using the same ALL_CURRENT_STATES property as
# GalaxyBudsClient RenamePageViewModel. No WRITE_PROPERTY or rename request.
[CmdletBinding()]
param([string]$Address='02:00:00:00:00:01', [Parameter(Mandatory)][string]$OutputPath)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
if (-not ('BudsResearch.Rfcomm' -as [type])) { Add-Type -Path (Join-Path $PSScriptRoot 'BudsTransport.cs') }
$basePath = [IO.Path]::GetFullPath($OutputPath)
$wire = [IO.File]::Create($basePath + '.rx.bin')
$events = [IO.StreamWriter]::new($basePath + '.jsonl', $false, [Text.UTF8Encoding]::new($false))
$link = [BudsResearch.Rfcomm]::new($true)
$result = [ordered]@{utc=[DateTime]::UtcNow.ToString('o');address=$Address;protocol='SMEP READ_PROPERTY ALL_CURRENT_STATES';connected=$false;read_status='NotStarted';live_name=$null;properties=@();error=$null}
try {
    $link.Connect($Address,10000)
    $result.connected=$true
    $tx=$link.SendSmepRead(0x0200)
    $events.WriteLine((@{kind='tx';hex=[Convert]::ToHexString($tx)} | ConvertTo-Json -Compress))
    $timer=[Diagnostics.Stopwatch]::StartNew()
    while($timer.ElapsedMilliseconds -lt 8000 -and $result.read_status -ne 'Success') {
        $frames=$link.Read(250)
        if($link.LastRead.Length) { $wire.Write($link.LastRead,0,$link.LastRead.Length) }
        foreach($frame in $frames) {
            $events.WriteLine((@{kind='rx';hex=[Convert]::ToHexString($frame.Raw)} | ConvertTo-Json -Compress))
            $p=$frame.Payload
            if($frame.Id -ne 1 -or $p.Length -lt 3 -or $p[0] -ne 68 -or [BitConverter]::ToUInt16($p,1) -ne 0x0200) { continue }
            if($frame.Fragment) { throw 'Fragmented SMEP response requires explicit reassembly; not treated as complete.' }
            $offset=3
            $seen=[Collections.Generic.HashSet[int]]::new()
            while($offset -lt $p.Length) {
                if($p.Length-$offset -lt 3) { throw 'Truncated SMEP TLV header' }
                $property=[int][BitConverter]::ToUInt16($p,$offset)
                $length=[int]$p[$offset+2]
                $offset+=3
                if($offset+$length -gt $p.Length) { throw 'Truncated SMEP TLV value' }
                if(-not $seen.Add($property)) { throw 'Duplicate property in SMEP state response' }
                $value=[byte[]]::new($length)
                if($length) { [Array]::Copy($p,$offset,$value,0,$length) }
                $result.properties+=@{id=$property;hex=[Convert]::ToHexString($value)}
                if($property -eq 550) { $result.live_name=[Text.UTF8Encoding]::new($false,$true).GetString($value) }
                $offset+=$length
            }
            if($null -eq $result.live_name) { throw 'State response has no STATE_CURRENT_NAME property' }
            $result.read_status='Success'
        }
    }
    if($result.read_status -ne 'Success') { throw 'No complete SMEP name response within 8 seconds' }
} catch {
    $result.read_status='Failed'
    $result.error=$_.Exception.Message
} finally {
    $result.invalid_frames=$link.Parser.RejectedCandidates
    $result.sent_bytes=$link.SentBytes
    $result.received_bytes=$link.ReceivedBytes
    $link.Dispose(); $wire.Dispose(); $events.Dispose()
    $result | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $basePath -Encoding utf8
}
[pscustomobject]@{read_status=$result.read_status;live_name=$result.live_name;properties=$result.properties.Count;error=$result.error;output=$basePath} | ConvertTo-Json
if($result.read_status -ne 'Success') { exit 1 }
