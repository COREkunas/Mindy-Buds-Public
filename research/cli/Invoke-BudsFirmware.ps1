[CmdletBinding()]
param(
    [string]$Address = '02:00:00:00:00:01',
    [string]$Image = (Join-Path $PSScriptRoot '..\offline-probe\R640XXU0AZD2-labprobe-OFFLINE-UNVERIFIED.candidate.bin'),
    [switch]$Install,
    [ValidateRange(60,1800)][int]$MaximumSeconds = 1200,
    [ValidateRange(1,60)][int]$PostTransferObserveSeconds = 10
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Add-Type -Path (Join-Path $PSScriptRoot 'BudsTransport.cs')
Add-Type -Path (Join-Path $PSScriptRoot 'BudsFotaImage.cs')
. (Join-Path $PSScriptRoot 'Observe-BudsFotaCompletion.ps1')
$imagePath = (Resolve-Path -LiteralPath $Image).Path
$firmware = [BudsResearch.FotaImage]::new([IO.File]::ReadAllBytes($imagePath))
if (-not $Install) {
    [pscustomobject]@{ mode='offline_validation_only'; image=$imagePath; sha256=$firmware.Sha256; profile=$firmware.Profile;
        table_hex=[Convert]::ToHexString($firmware.Table()); segment_bytes=[BudsResearch.FotaImage]::SegmentSize;
        install_requested=$false } | ConvertTo-Json
    return
}
if ($Address -ne '02:00:00:00:00:01') { throw 'This installation is pinned to the user-authorized paired device.' }
$run = Join-Path $PSScriptRoot ('..\firmware-transfers\' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff'))
$null = New-Item -ItemType Directory -Path $run -Force
$run = (Resolve-Path -LiteralPath $run).Path
$events = [IO.StreamWriter]::new((Join-Path $run 'events.jsonl'),$false,[Text.UTF8Encoding]::new($false))
$events.AutoFlush = $true
$rx = [IO.File]::Create((Join-Path $run 'wire.rx.bin'))
$tx = [IO.File]::Create((Join-Path $run 'wire.tx.bin'))
$link = [BudsResearch.Rfcomm]::new()
$clock = [Diagnostics.Stopwatch]::StartNew()
$queue = [Collections.Generic.Queue[BudsResearch.Frame]]::new()
$summary = [ordered]@{ started_utc=[DateTime]::UtcNow.ToString('o'); authorized_action='Continue the user-authorized staged firmware experiment and autonomous preparation; exact reviewed image only, with fresh same-connection preflight';
    target=$Address; image=$imagePath; image_sha256=$firmware.Sha256; profile=$firmware.Profile;
    source_reference='GalaxyBudsClient 754b6fdfb1c151b022cece775c8aaad4eb185afa';
    firmware_open_sent=$false; session_accepted=$false; mtu=0; segment=$null;
    bytes_sent_in_fragments=0L; contiguous_segment_bytes_sent=0; data_frames_sent=0;
    request_high_bit_count=0; preflight=$null; result=$null; error=$null; transfer_accepted=$false;
    boot_verified=$false; probe_observed=$false; recovery_verified=$false;
    post_transfer_observation=$null; output=$run }
$script:latestStatus=$null
$script:versions=@()
$script:managerReady=$false
$script:debugReady=$false
function Event([string]$Kind,$Data) {
    $events.WriteLine((@{utc=[DateTime]::UtcNow.ToString('o');ms=$clock.ElapsedMilliseconds;kind=$Kind;data=$Data} | ConvertTo-Json -Depth 6 -Compress))
}
function Send-Diagnostic([byte]$Id,[byte[]]$Payload=@()) {
    $raw=$link.Send($Id,$Payload); $tx.Write($raw,0,$raw.Length); $tx.Flush()
    Event 'tx_diagnostic' @{id=[int]$Id;hex=[Convert]::ToHexString($raw)}
}
function Send-Fota([byte]$Id,[byte[]]$Payload) {
    $raw=$link.SendFirmware($Id,$Payload); $tx.Write($raw,0,$raw.Length); $tx.Flush()
    if($Id -eq 189) {
        Event 'tx_firmware_data' @{id=189;offset=([BitConverter]::ToUInt32($Payload,0) -band 0x7fffffff);bytes=$Payload.Length-4;last=([BitConverter]::ToUInt32($Payload,0) -band 0x80000000) -eq 0}
    } else { Event 'tx_firmware_control' @{id=[int]$Id;hex=[Convert]::ToHexString($raw)} }
}
function Read-Frame([int]$TimeoutMs=250) {
    if($queue.Count) { return $queue.Dequeue() }
    foreach($frame in $link.Read($TimeoutMs)) {
        Event 'rx' @{id=[int]$frame.Id;header=[int]$frame.Header;payload_hex=[Convert]::ToHexString($frame.Payload)}
        if($frame.Id -eq 97 -and $frame.Payload.Length -ge 8) {
            $script:latestStatus=@{left=[int]$frame.Payload[2];right=[int]$frame.Payload[3];coupled=($frame.Payload[4] -ne 0);
                placement_left=($frame.Payload[6] -shr 4);placement_right=($frame.Payload[6] -band 15);case=[int]$frame.Payload[7];observed_ms=$clock.ElapsedMilliseconds}
        } elseif($frame.Id -eq 96 -and $frame.Payload.Length -ge 7) {
            $script:latestStatus=@{left=[int]$frame.Payload[1];right=[int]$frame.Payload[2];coupled=($frame.Payload[3] -ne 0);
                placement_left=($frame.Payload[5] -shr 4);placement_right=($frame.Payload[5] -band 15);case=[int]$frame.Payload[6];observed_ms=$clock.ElapsedMilliseconds}
        }
        if($frame.Id -eq 104) {
            $script:versions=@([regex]::Matches([Text.Encoding]::ASCII.GetString($frame.Payload),'R640[A-Z0-9]{8}') | ForEach-Object Value)
        }
        if($frame.Id -eq 136 -and $frame.Payload.Length -ge 1 -and $frame.Payload[0] -eq 0) {$script:managerReady=$true}
        if($frame.Id -eq 38 -and [Text.Encoding]::ASCII.GetString($frame.Payload).Contains($firmware.ExpectedInstalledVersion)) {$script:debugReady=$true}
        $queue.Enqueue($frame)
    }
    if($link.LastRead.Length) {$rx.Write($link.LastRead,0,$link.LastRead.Length);$rx.Flush()}
    if($queue.Count) {return $queue.Dequeue()}
    return $null
}
try {
    Event 'authorization' @{user_request='User authorized modified firmware installation and autonomous continuation toward earbud audio export. Only the exact reviewed candidate is admitted.';recovery_not_verified=$true;profile=$firmware.Profile;baseline=$firmware.ExpectedInstalledVersion}
    $link.Connect($Address,10000)
    $connectedAt=$clock.ElapsedMilliseconds
    Event 'connected' @{}
    Send-Diagnostic 136 ([byte[]]@(1,2,34))
    Send-Diagnostic 38
    $preflightEnd=$clock.ElapsedMilliseconds+15000
    while($clock.ElapsedMilliseconds -lt $preflightEnd) {
        $preflightFrame=Read-Frame 250
        if($null -ne $preflightFrame -and $preflightFrame.Id -eq 185 -and $preflightFrame.Payload.Length -eq 2) {
            Send-Fota 185 ([byte[]]@(1))
            Event 'previous_fota_result_ack' @{payload_hex=[Convert]::ToHexString($preflightFrame.Payload)}
        }
        # AZD2 schedules any prior FOTA result five seconds after SPP connects.
        # Drain that notification and the receive queue before opening a new session.
        if($null -ne $script:latestStatus -and $script:versions.Count -ge 2 -and $script:managerReady -and $script:debugReady -and $queue.Count -eq 0 -and $clock.ElapsedMilliseconds-$connectedAt -ge 8000) { break }
    }
    if(-not $script:managerReady -or -not $script:debugReady) {throw 'Manager handshake/debug version response incomplete; no OTA session opened.'}
    if($null -eq $script:latestStatus) {throw 'No fresh battery/coupling status; no OTA session opened.'}
    $s=$script:latestStatus
    if(-not $s.coupled -or $s.left -lt 30 -or $s.left -gt 100 -or $s.right -lt 30 -or $s.right -gt 100) {
        throw 'Both coupled earbuds and batteries of at least 30% required; no OTA session opened.'
    }
    if($script:versions.Count -ne 2 -or @($script:versions | Where-Object {$_ -ne $firmware.ExpectedInstalledVersion}).Count) {
        throw ('Expected '+$firmware.ExpectedInstalledVersion+' on both earbuds; observed: '+($script:versions -join ', '))
    }
    $summary.preflight=@{status=$s;versions=$script:versions;image_crc_validated=$true;manager_ack=$script:managerReady;debug_version_reply=$script:debugReady;connected_ms=$clock.ElapsedMilliseconds-$connectedAt}
    Event 'preflight_pass' $summary.preflight
    Write-Output ('Preflight OK: L={0}% R={1}%, versions={2}. Starting authorized candidate transfer.' -f $s.left,$s.right,($script:versions -join ','))
    $summary.firmware_open_sent=$true
    Send-Fota 187 $firmware.Table()
    $openedAt=$clock.ElapsedMilliseconds
    $lastFota=$openedAt
    $lastProgress=-1
    $mtu=0
    $currentSegment=-1
    $finished=$false
    while(-not $finished -and $clock.ElapsedMilliseconds -lt $MaximumSeconds*1000) {
        $frame=Read-Frame 250
        if($null -eq $frame) {
            $idleLimit=if($summary.contiguous_segment_bytes_sent -eq [BudsResearch.FotaImage]::SegmentSize) {180000} else {60000}
            if(-not $summary.session_accepted -and $clock.ElapsedMilliseconds-$openedAt -gt 20000) {throw 'FOTA_OPEN response timeout.'}
            if($clock.ElapsedMilliseconds-$lastFota -gt $idleLimit) {throw 'No FOTA progress within the bounded response interval.'}
            continue
        }
        $payload=$frame.Payload
        switch([int]$frame.Id) {
            187 {
                $lastFota=$clock.ElapsedMilliseconds
                if($payload.Length -lt 1) {throw 'Truncated FOTA_OPEN reply.'}
                Event 'session_result' @{code=[int]$payload[0]}
                if($payload[0] -ne 0) {throw ('FOTA_OPEN rejected with result '+[int]$payload[0])}
                $summary.session_accepted=$true
                Write-Output 'FOTA session accepted.'
            }
            188 {
                $lastFota=$clock.ElapsedMilliseconds
                if(-not $summary.session_accepted -or $payload.Length -ne 3) {throw 'Unexpected FOTA_CONTROL ordering/size.'}
                $parameter=[int][BitConverter]::ToInt16($payload,1)
                if($payload[0] -eq 0) {
                    if($parameter -lt 1) {throw 'Invalid device MTU.'}
                    $mtu=[Math]::Min(650,$parameter)
                    $summary.mtu=$mtu
                    Send-Fota 188 ([byte[]](@(0)+[BitConverter]::GetBytes([int16]$mtu)))
                    Write-Output ('Negotiated MTU: '+$mtu)
                } elseif($payload[0] -eq 1) {
                    if($parameter -ne [BudsResearch.FotaImage]::SegmentId) {throw 'Device requested a segment absent from the pinned image.'}
                    $currentSegment=$parameter; $summary.segment=$parameter
                    Send-Fota 188 ([byte[]](@(1)+[BitConverter]::GetBytes([int16]$parameter)))
                } else {throw ('Unknown FOTA control: '+[int]$payload[0])}
            }
            189 {
                $lastFota=$clock.ElapsedMilliseconds
                if(-not $summary.session_accepted -or $mtu -le 0 -or $currentSegment -ne 6 -or $payload.Length -ne 5) {throw 'Invalid download request/order.'}
                $requestHeader=[BitConverter]::ToUInt32($payload,0)
                $offset=[int]($requestHeader -band 0x7fffffff)
                $packets=[int]$payload[4]
                if($requestHeader -band 0x80000000) {$summary.request_high_bit_count++}
                if($packets -lt 1 -or $offset -lt 0 -or $offset -ge [BudsResearch.FotaImage]::SegmentSize -or $offset -gt $summary.contiguous_segment_bytes_sent) {
                    throw ('Unexpected download range/resume: offset={0} packets={1}' -f $offset,$packets)
                }
                for($i=0;$i -lt $packets;$i++) {
                    $partOffset=$offset+$i*$mtu
                    if($partOffset -ge [BudsResearch.FotaImage]::SegmentSize) {break}
                    $part=$firmware.Fragment($partOffset,$mtu)
                    Send-Fota 189 $part
                    $summary.bytes_sent_in_fragments+=$part.Length-4
                    $summary.data_frames_sent++
                    $summary.contiguous_segment_bytes_sent=[Math]::Max($summary.contiguous_segment_bytes_sent,$partOffset+$part.Length-4)
                    if($summary.bytes_sent_in_fragments -gt 3L*[BudsResearch.FotaImage]::SegmentSize) {throw 'Excessive retransmission budget.'}
                }
                $percent=[int][Math]::Floor(100*$summary.contiguous_segment_bytes_sent/[double][BudsResearch.FotaImage]::SegmentSize)
                if($percent -ge $lastProgress+5 -or $percent -eq 100) {
                    Write-Output ('Sent {0}% ({1}/{2} bytes)' -f $percent,$summary.contiguous_segment_bytes_sent,[BudsResearch.FotaImage]::SegmentSize)
                    $lastProgress=$percent
                }
            }
            190 {
                $lastFota=$clock.ElapsedMilliseconds
                if($payload.Length -lt 3) {throw 'Truncated FOTA_UPDATE.'}
                if($payload[0] -eq 0) {
                    Event 'device_progress' @{percent=[int]$payload[1];result_code=[int]$payload[2]}
                    Write-Output ('Device update progress: {0}% (code {1})' -f $payload[1],$payload[2])
                } elseif($payload[0] -eq 1) {
                    $resultWord=[int][BitConverter]::ToUInt16($payload,1)
                    if($resultWord -eq 0 -and $summary.contiguous_segment_bytes_sent -ne [BudsResearch.FotaImage]::SegmentSize) {throw 'Premature update success before full file coverage.'}
                    Send-Fota 190 ([byte[]]@(1))
                    $summary.result=@{message='FOTA_UPDATE';state=[int]$payload[1];code=[int]$payload[2];r640_result_word=('0x{0:X4}' -f $resultWord);raw_payload_hex=[Convert]::ToHexString($payload)}
                    if($resultWord -ne 0) {throw ('Device stopped update: R640 result 0x{0:X4}, transmitted {1} image bytes' -f $resultWord,$summary.bytes_sent_in_fragments)}
                    $summary.transfer_accepted=$true; $finished=$true
                } else {throw 'Unknown FOTA_UPDATE type.'}
            }
            185 {
                $lastFota=$clock.ElapsedMilliseconds
                if($payload.Length -lt 2) {throw 'Truncated FOTA_RESULT.'}
                if($payload[0] -eq 0 -and $payload[1] -eq 0 -and $summary.contiguous_segment_bytes_sent -ne [BudsResearch.FotaImage]::SegmentSize) {throw 'Premature result before full file coverage.'}
                Send-Fota 185 ([byte[]]@(1))
                $summary.result=@{message='FOTA_RESULT';result=[int]$payload[0];code=[int]$payload[1]}
                if($payload[0] -ne 0 -or $payload[1] -ne 0) {throw ('Device did not report completed application: updated={0}, downloaded={1}; exact cause unknown' -f $payload[0],$payload[1])}
                $summary.transfer_accepted=$true; $finished=$true
            }
        }
    }
    if(-not $finished) {throw 'Overall transfer deadline reached.'}
    Event 'transfer_accepted' $summary.result
    # send() success does not prove delivery. Do not immediately call closesocket /
    # WSACleanup after the final ACK. Bluetooth has no TCP-style half-close, so keep
    # reading until a peer close or a bounded deadline. This is instrumentation,
    # not proof that an ACK was consumed or that the new application booted.
    $summary.post_transfer_observation = Receive-BudsFotaCompletion `
        -ReadFrame { param($wait) Read-Frame $wait } `
        -Acknowledge { param($id) Send-Fota $id ([byte[]]@(1)) } `
        -OnEvent { param($kind,$data) Event $kind $data } `
        -Seconds $PostTransferObserveSeconds
    Event 'post_transfer_observation' $summary.post_transfer_observation
    Write-Output 'Device accepted transfer. Firmware installation/reboot and the runtime probe still need verification.'
} catch {
    $summary.error=$_.Exception.Message
    Event 'error' @{message=$summary.error}
    Write-Output ('Transfer stopped: '+$summary.error)
} finally {
    $summary.elapsed_ms=$clock.ElapsedMilliseconds
    $summary.sent_wire_bytes=$link.SentBytes
    $summary.received_wire_bytes=$link.ReceivedBytes
    $summary.invalid_frames=$link.Parser.RejectedCandidates
    $summary.discarded_bytes=$link.Parser.DiscardedBytes
    $link.Dispose()
    $rx.Dispose();$tx.Dispose();$events.Dispose()
    $summary | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $run 'summary.json') -Encoding utf8
    Write-Output ('Saved transfer record: '+$run)
}
if(-not $summary.transfer_accepted) {exit 1}
