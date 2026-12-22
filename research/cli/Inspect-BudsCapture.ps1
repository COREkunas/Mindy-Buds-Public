param([Parameter(Mandatory)][string]$RunDirectory)
$ErrorActionPreference='Stop'
if (-not ('BudsResearch.Parser' -as [type])) { Add-Type -Path (Join-Path $PSScriptRoot 'BudsTransport.cs') }
$dir=(Resolve-Path -LiteralPath $RunDirectory).Path
$wirePath=Join-Path $dir 'wire.rx.bin'
$parser=[BudsResearch.Parser]::new()
$stream=[IO.File]::OpenRead($wirePath)
$frames=[Collections.Generic.List[BudsResearch.Frame]]::new()
try {
    $buffer=[byte[]]::new(8192)
    while(($n=$stream.Read($buffer,0,$buffer.Length)) -gt 0) {
        $piece=[byte[]]::new($n); [Array]::Copy($buffer,$piece,$n)
        foreach($frame in $parser.Feed($piece)) { $frames.Add($frame) }
    }
} finally { $stream.Dispose() }
$report=[ordered]@{
    source=$wirePath; wire_bytes=(Get-Item -LiteralPath $wirePath).Length
    valid_frames=$frames.Count; invalid_candidates=$parser.RejectedCandidates
    discarded_bytes=$parser.DiscardedBytes; pending_bytes=$parser.PendingBytes
    frame_counts=@($frames | Group-Object Id | ForEach-Object { @{id=[int]$_.Name;count=$_.Count} })
    firmware=$null; trace_declared_bytes=$null; trace_received_bytes=0; trace_received_ranges=@()
    trace_sections=@(); audio_magic_candidates=@(); confirmed_audio=$false
    limitation='Diagnostic data and signature matches are not proof of audio. Raw PCM cannot be excluded by a signature search.'
}
foreach($frame in $frames) {
    if($frame.Id -eq 104 -and [Text.Encoding]::ASCII.GetString($frame.Payload) -match 'R640[A-Z0-9]{8,}') { $report.firmware=$Matches[0] }
}
$isCore=@($frames | Where-Object Id -eq 50).Count -gt 0
$metaId=if($isCore) { 49 } else { 52 }
$dataId=if($isCore) { 50 } else { 53 }
$kind=if($isCore) { 'core' } else { 'trace' }
$report.dump_kind=$kind
$meta=$frames | Where-Object Id -eq $metaId | Select-Object -First 1
if($null -ne $meta -and $meta.Payload.Length -ge 6) {
    $size=[BitConverter]::ToInt32($meta.Payload,0)
    $chunk=[int][BitConverter]::ToInt16($meta.Payload,4)
    if($size -lt 0 -or $size -gt 16MB) { throw 'Invalid captured size' }
    $report.trace_declared_bytes=$size
    $blob=[byte[]]::new($size)
    $seen=[Collections.BitArray]::new($size)
    foreach($frame in $frames | Where-Object Id -eq $dataId) {
        if($frame.Payload.Length -lt 6) { throw 'Invalid segment' }
        $offset=[BitConverter]::ToInt32($frame.Payload,0)
        $count=[int][BitConverter]::ToInt16($frame.Payload,4)
        if($offset -lt 0 -or $count -le 0 -or $offset+[long]$count -gt $size -or $count -gt $frame.Payload.Length-6) { throw 'Segment out of bounds' }
        if($count -ne $frame.Payload.Length-6) {
            if(-not $isCore -or $offset+$count -ne $size -or $frame.Payload.Length-6 -ne $chunk) { throw 'Unexpected segment padding' }
            for($pad=6+$count;$pad -lt $frame.Payload.Length;$pad++) { if($frame.Payload[$pad] -ne 255) { throw 'Unexpected core tail padding' } }
        }
        for($i=0;$i -lt $count;$i++) {
            if($seen[$offset+$i] -and $blob[$offset+$i] -ne $frame.Payload[6+$i]) { throw 'Conflicting segment' }
            if(-not $seen[$offset+$i]) { $report.trace_received_bytes++; $seen[$offset+$i]=$true }
            $blob[$offset+$i]=$frame.Payload[6+$i]
        }
    }
    $start=-1
    for($i=0;$i -le $size;$i++) {
        if($i -lt $size -and $seen[$i]) { if($start -lt 0) { $start=$i } }
        elseif($start -ge 0) { $report.trace_received_ranges+=@{offset=$start;length=$i-$start}; $start=-1 }
    }
    $sections=[Collections.Generic.List[string]]::new()
    foreach($range in $report.trace_received_ranges) {
        $ascii=[Text.Encoding]::ASCII.GetString($blob,$range.offset,$range.length)
        foreach($match in [regex]::Matches($ascii,'(?m)^#[\x20-\x7E]{2,100}')) { $sections.Add($match.Value.Trim()) }
        foreach($marker in @('RIFF','OggS','fLaC','#!AMR')) {
            $pos=$ascii.IndexOf($marker,[StringComparison]::Ordinal)
            if($pos -ge 0) { $report.audio_magic_candidates+=@{marker=$marker;offset=$range.offset+$pos} }
        }
        [IO.File]::WriteAllText((Join-Path $dir ('{0}.received-{1}-{2}.txt' -f $kind,$range.offset,$range.length)), $ascii, [Text.UTF8Encoding]::new($false))
    }
    $report.trace_sections=@($sections | Select-Object -Unique)
    $report.trace_complete=($report.trace_received_bytes -eq $size)
    if($report.trace_complete) { [IO.File]::WriteAllBytes((Join-Path $dir ('reconstructed-'+$kind+'.bin')),$blob) }
    if($isCore) {
        foreach($key in @($report.Keys | Where-Object { $_ -like 'trace_*' })) {
            $report[$key.Replace('trace_','core_')]=$report[$key]; $report.Remove($key)
        }
    }
}
$report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $dir 'capture-analysis.json') -Encoding utf8
$report | ConvertTo-Json -Depth 8
