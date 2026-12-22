[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$')][string]$Address,
    [ValidateSet('Probe','Trace','Core','HiddenInfo')][string]$Mode = 'Probe',
    [ValidateRange(5,180)][int]$DurationSeconds = 40,
    [ValidateRange(496,65536)][int]$TraceRequestBytes = 15872,
    [string]$OutputRoot = (Join-Path $PSScriptRoot '..\diagnostics'),
    [switch]$SkipManagerInfo,
    [switch]$AcknowledgeFotaResult,
    [switch]$ReadPersonalName,
    [string]$StartTraceOnFile
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if (-not ('BudsResearch.Rfcomm' -as [type])) { Add-Type -Path (Join-Path $PSScriptRoot 'BudsTransport.cs') }
$run = Join-Path $OutputRoot ((Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-' + $Mode.ToLowerInvariant())
$null = New-Item -ItemType Directory -Path $run -Force
$run = (Resolve-Path -LiteralPath $run).Path
$log = [IO.StreamWriter]::new((Join-Path $run 'packets.jsonl'), $false, [Text.UTF8Encoding]::new($false))
$log.AutoFlush = $true
$wire = [IO.File]::Create((Join-Path $run 'wire.rx.bin'))
$clock = [Diagnostics.Stopwatch]::StartNew()
$link = [BudsResearch.Rfcomm]::new()
$inbox = [Collections.Generic.Queue[BudsResearch.Frame]]::new()
$summary = [ordered]@{ mode=$Mode; started_utc=[DateTime]::UtcNow.ToString('o'); connected=$false; success=$false; audio_exported=$false; firmware=$null; valid_frames=0; received_ids=@{}; error=$null; responses=@(); fota_results=@(); output=$run }
$sessionOpen = $false
$hidden = $false
function Write-Event([string]$Kind, $Data) {
    $entry = [ordered]@{ utc=[DateTime]::UtcNow.ToString('o'); ms=$clock.ElapsedMilliseconds; kind=$Kind; data=$Data }
    $log.WriteLine(($entry | ConvertTo-Json -Depth 8 -Compress))
}
function Send-Request([byte]$Id, [byte[]]$Payload = @()) {
    $raw = $link.Send($Id, $Payload)
    Write-Event 'tx' @{ id=[int]$Id; hex=[Convert]::ToHexString($raw) }
}
function Read-One([int]$TimeoutMs) {
    if ($inbox.Count) { return $inbox.Dequeue() }
    $deadline = $clock.ElapsedMilliseconds + $TimeoutMs
    do {
        $remaining = [int][Math]::Max(0, $deadline - $clock.ElapsedMilliseconds)
        $batch = $link.Read([Math]::Min(250, $remaining))
        if ($link.LastRead.Length) {
            $wire.Write($link.LastRead, 0, $link.LastRead.Length)
            $wire.Flush()
            Write-Event 'wire_rx' @{ bytes=$link.LastRead.Length; hex=[Convert]::ToHexString($link.LastRead) }
        }
        foreach ($frame in $batch) {
            $summary.valid_frames++
            $key = [string]$frame.Id
            if (-not $summary.received_ids.ContainsKey($key)) { $summary.received_ids[$key] = 0 }
            $summary.received_ids[$key]++
            $ascii = [Text.Encoding]::ASCII.GetString($frame.Payload)
            if ($frame.Id -in @(36,99,104) -and $ascii -match 'R640[A-Z0-9]{8,}') { $summary.firmware = $Matches[0] }
            Write-Event 'rx' @{ id=[int]$frame.Id; header=[int]$frame.Header; fragment=$frame.Fragment; bytes=$frame.Payload.Length; hex=[Convert]::ToHexString($frame.Raw) }
            if ($AcknowledgeFotaResult -and $frame.Id -eq 185 -and $frame.Payload.Length -eq 2) {
                $ack = $link.SendFirmware(185, [byte[]]@(1))
                Write-Event 'tx_fota_result_ack' @{id=185;hex=[Convert]::ToHexString($ack)}
                $summary.fota_results += @{result=[int]$frame.Payload[0];code=[int]$frame.Payload[1];acknowledged=$true}
                Write-Host ('Final FOTA result acknowledged: result={0} code={1}' -f $frame.Payload[0],$frame.Payload[1])
            }
            $inbox.Enqueue($frame)
        }
        if ($inbox.Count) { return $inbox.Dequeue() }
    } while ($clock.ElapsedMilliseconds -lt $deadline)
    return $null
}
function Wait-Reply([byte]$Id, [int]$TimeoutMs = 3500) {
    $deadline = $clock.ElapsedMilliseconds + $TimeoutMs
    while ($clock.ElapsedMilliseconds -lt $deadline) {
        $frame = Read-One ([int][Math]::Max(1, $deadline - $clock.ElapsedMilliseconds))
        if ($null -ne $frame -and $frame.Id -eq $Id) { return $frame }
    }
    Write-Event 'reply_timeout' @{ id=[int]$Id }
    return $null
}
function Query([byte]$Id, [byte[]]$Payload = @(), [int]$TimeoutMs = 3500) {
    Send-Request $Id $Payload
    $frame = Wait-Reply $Id $TimeoutMs
    if ($null -ne $frame) {
        $text = [Text.Encoding]::ASCII.GetString($frame.Payload)
        $printable = [regex]::Replace($text, '[^\x20-\x7E]', '.')
        $summary.responses += @{ id=[int]$Id; bytes=$frame.Payload.Length; printable=$printable; hex=[Convert]::ToHexString($frame.Payload) }
        if ($text -match 'R640[A-Z0-9]{8,}') { $summary.firmware = $Matches[0] }
        Write-Host ('Reply {0}: {1} bytes; {2}' -f $Id, $frame.Payload.Length, $printable)
    }
    return $frame
}
try {
    Write-Event 'start' @{ mode=$Mode; service='2e73a4ad-332d-41fc-90e2-16bef06523f2'; transport='Native Winsock RFCOMM'; sockaddr_size=[BudsResearch.Rfcomm]::AddressStructSize }
    $link.Connect($Address, 10000)
    $summary.connected = $true
    Write-Host 'RFCOMM connected.'
    Write-Event 'connected' @{}
    if (-not $SkipManagerInfo) { Send-Request 136 ([byte[]]@(1,2,34)) }
    if ($Mode -eq 'Probe') {
        $end = $clock.ElapsedMilliseconds + 1000 * $DurationSeconds
        if ($ReadPersonalName) {$null = Query 211}
        foreach ($id in @(38,40,60)) { $null = Query $id }
        while ($clock.ElapsedMilliseconds -lt $end) {
            $idleEnd = [Math]::Min($end, $clock.ElapsedMilliseconds + 5000)
            while ($clock.ElapsedMilliseconds -lt $idleEnd) { $null = Read-One ([int][Math]::Min(250, $idleEnd - $clock.ElapsedMilliseconds)) }
            if ($clock.ElapsedMilliseconds -lt $end) { $null = Query 38 }
        }
        if ($summary.valid_frames -lt 1) { throw 'No CRC-validated frames received.' }
    } elseif ($Mode -eq 'HiddenInfo') {
        $hidden = $true
        $entered = Query 18 ([byte[]]@(1))
        if ($null -eq $entered -or $entered.Payload.Length -lt 1 -or $entered.Payload[0] -ne 0) { throw 'Hidden diagnostic session not acknowledged.' }
        foreach ($cmd in @('0004','0005','0006','F012')) { $null = Query 19 ([Text.Encoding]::ASCII.GetBytes($cmd)) }
        if (-not @($summary.responses | Where-Object id -eq 19).Count) { throw 'No hidden GET replies received.' }
    } else {
        if($StartTraceOnFile){
            if($Mode -ne 'Trace'){throw 'Signal synchronization is only supported for Trace.'}
            if(Test-Path -LiteralPath $StartTraceOnFile){throw 'Trace signal must not exist before this run.'}
            Write-Host 'TRACE READY: waiting up to 45 seconds for the replay signal.'
            $waitUntil=$clock.ElapsedMilliseconds+45000
            while(-not (Test-Path -LiteralPath $StartTraceOnFile)){
                if($clock.ElapsedMilliseconds -ge $waitUntil){throw 'Replay signal deadline.'}
                $null=Read-One 50
            }
            Start-Sleep -Milliseconds 150
        }
        $dumpKey = if ($Mode -eq 'Core') { 'core' } else { 'trace' }
        $dataId = if ($Mode -eq 'Core') { 50 } else { 53 }
        $completeId = if ($Mode -eq 'Core') { 51 } else { 54 }
        $sessionOpen = $true
        $open = Query 58
        if ($null -eq $open -or $open.Payload.Length -lt 1 -or $open.Payload[0] -ne 0) { throw 'Log session not acknowledged successfully.' }
        $trace = if ($Mode -eq 'Core') { Query 49 } else { Query 52 ([byte[]]@(0)) }
        $minimumMetadata = if ($Mode -eq 'Core') { 6 } else { 8 }
        if ($null -eq $trace -or $trace.Payload.Length -lt $minimumMetadata) { throw 'No valid dump metadata.' }
        $size = [BitConverter]::ToInt32($trace.Payload, 0)
        $chunk = [int][BitConverter]::ToInt16($trace.Payload, 4)
        if ($size -lt 0 -or $size -gt 16MB -or $chunk -le 0 -or $chunk -gt 1014) { throw "Invalid trace bounds: size=$size chunk=$chunk" }
        $summary[($dumpKey+'_size')] = $size
        $summary[($dumpKey+'_chunk')] = $chunk
        $summary[($dumpKey+'_request_bytes')] = $TraceRequestBytes
        $window = [int]([Math]::Max(1,[Math]::Floor($TraceRequestBytes / [double]$chunk)) * $chunk)
        $summary[($dumpKey+'_aligned_window')] = $window
        if ($Mode -eq 'Trace') { $summary.trace_device = [int]$trace.Payload[6] }
        $buffer = [byte[]]::new($size)
        $seen = [Collections.BitArray]::new($size)
        $received = 0
        $end = $clock.ElapsedMilliseconds + $DurationSeconds * 1000
        $requestOffset = 0
        $requestEnd = [Math]::Min($window,$size)
        $retries = 0
        if ($size -gt 0) { Send-Request $dataId ([byte[]]([BitConverter]::GetBytes(0) + [BitConverter]::GetBytes($requestEnd))) }
        try {
            while ($received -lt $size -and $clock.ElapsedMilliseconds -lt $end) {
                $frame = Read-One 3000
                if ($null -eq $frame) {
                    if ($retries -ge 3) { throw "Trace stalled after three range retries: $received / $size bytes." }
                    while ($requestOffset -lt $size -and $seen[$requestOffset]) { $requestOffset++ }
                    $retries++
                    Write-Event 'trace_retry' @{ offset=$requestOffset; received=$received; attempt=$retries }
                    $requestEnd = [Math]::Min($requestOffset+$window,$size)
                    Send-Request $dataId ([byte[]]([BitConverter]::GetBytes($requestOffset) + [BitConverter]::GetBytes($requestEnd-$requestOffset)))
                    continue
                }
                if ($frame.Id -eq $dataId) {
                    if ($frame.Payload.Length -lt 6) { throw 'Truncated trace data header' }
                    $offset = [BitConverter]::ToInt32($frame.Payload, 0)
                    $count = [BitConverter]::ToInt16($frame.Payload, 4)
                    if ($offset -lt 0 -or $count -le 0 -or $offset + [long]$count -gt $size -or $count -gt $frame.Payload.Length - 6) { throw 'Invalid dump segment bounds' }
                    if ($count -ne $frame.Payload.Length - 6) {
                        if ($Mode -ne 'Core' -or $offset+$count -ne $size -or $frame.Payload.Length-6 -ne $chunk) { throw 'Unexpected dump padding' }
                        for ($pad=6+$count; $pad -lt $frame.Payload.Length; $pad++) { if ($frame.Payload[$pad] -ne 255) { throw 'Unexpected core tail padding' } }
                        Write-Event 'core_tail_padding' @{ bytes=$frame.Payload.Length-6-$count }
                    }
                    for ($i=0; $i -lt $count; $i++) {
                        if (-not $seen[$offset+$i]) { $seen[$offset+$i]=$true; $received++ }
                        elseif ($buffer[$offset+$i] -ne $frame.Payload[6+$i]) { throw 'Conflicting repeated trace data' }
                    }
                    [Array]::Copy($frame.Payload,6,$buffer,$offset,$count)
                    while ($requestOffset -lt $size -and $seen[$requestOffset]) { $requestOffset++ }
                    if ($requestOffset -ge $requestEnd -and $received -lt $size) {
                        $requestEnd = [Math]::Min($requestOffset+$window,$size)
                        Send-Request $dataId ([byte[]]([BitConverter]::GetBytes($requestOffset) + [BitConverter]::GetBytes($requestEnd-$requestOffset)))
                    }
                } elseif ($frame.Id -eq 59) {
                    throw "Earbud closed the diagnostic session after $received / $size bytes."
                }
            }
        } finally {
            $summary[($dumpKey+'_received_bytes')] = $received
            $summary[($dumpKey+'_complete')] = $received -eq $size
            $summary[($dumpKey+'_range_retries')] = $retries
            $ranges = [Collections.Generic.List[object]]::new()
            $rangeStart = -1
            for ($i=0; $i -le $size; $i++) {
                if ($i -lt $size -and $seen[$i]) { if ($rangeStart -lt 0) { $rangeStart=$i } }
                elseif ($rangeStart -ge 0) { $ranges.Add(@{offset=$rangeStart;length=$i-$rangeStart}); $rangeStart=-1 }
            }
            $summary[($dumpKey+'_received_ranges')] = $ranges.ToArray()
            $filename = if ($received -eq $size) { $dumpKey+'.bin' } else { $dumpKey+'.partial.bin' }
            if ($received -gt 0) { [IO.File]::WriteAllBytes((Join-Path $run $filename), $buffer) }
        }
        if ($received -ne $size) { throw "Trace deadline: received $received of $size bytes" }
        $finished = Query $completeId
        if ($null -eq $finished -or $finished.Payload.Length -lt 1 -or $finished.Payload[0] -ne 0) { throw 'Dump completion not acknowledged successfully.' }
        if ($Mode -eq 'Trace') { $null = Query 49 }
    }
    $summary.success = $true
} catch {
    $summary.error = $_.Exception.Message
    Write-Event 'error' @{ message=$_.Exception.Message }
    Write-Host ('Diagnostic result: ' + $_.Exception.Message)
} finally {
    if ($link.Connected) {
        try {
            if ($hidden) { Send-Request 18 ([byte[]]@(0)); $null = Wait-Reply 18 1000 }
            if ($sessionOpen) { Send-Request 59; $null = Wait-Reply 59 1000 }
        } catch { Write-Event 'cleanup_error' @{ message=$_.Exception.Message } }
    }
    $summary.elapsed_ms = $clock.ElapsedMilliseconds
    $summary.received_wire_bytes = $link.ReceivedBytes
    $summary.sent_wire_bytes = $link.SentBytes
    $summary.invalid_frame_candidates = $link.Parser.RejectedCandidates
    $summary.discarded_bytes = $link.Parser.DiscardedBytes
    $summary.pending_bytes = $link.Parser.PendingBytes
    $link.Dispose()
    Write-Event 'closed' @{}
    $log.Dispose()
    $wire.Dispose()
    $summary | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $run 'summary.json') -Encoding utf8
    Write-Host ('Saved: ' + $run)
}
if (-not $summary.success) { exit 1 }
