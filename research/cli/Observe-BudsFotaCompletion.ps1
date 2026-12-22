# Bounded final-ACK observation. No new OTA session or firmware payload is sent.
function Receive-BudsFotaCompletion {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][scriptblock]$ReadFrame,
        [Parameter(Mandatory)][scriptblock]$Acknowledge,
        [Parameter(Mandatory)][scriptblock]$OnEvent,
        [ValidateRange(1,60)][int]$Seconds = 10
    )
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $record = [ordered]@{
        requested_seconds=$Seconds; elapsed_ms=0; frames=0; acknowledgements=0;
        connection_end='observation_timeout'; connection_message=$null; result_notifications=@();
        apply_completed_notification=$false; error=$null; boot_verified=$false
    }
    while ($watch.ElapsedMilliseconds -lt $Seconds*1000) {
        try { $frame = & $ReadFrame 250 }
        catch {
            $exception = $_.Exception
            while ($null -ne $exception.InnerException) { $exception = $exception.InnerException }
            $record.connection_end = if ($exception -is [IO.EndOfStreamException]) {'peer_closed'} else {'read_error'}
            $record.connection_message = $exception.Message
            if ($record.connection_end -eq 'read_error' -and $null -eq $record.error) {
                $record.error = $exception.Message
            }
            break
        }
        if ($null -eq $frame) { continue }
        $record.frames++
        $payload = $frame.Payload
        if ($frame.Id -eq 185) {
            if ($payload.Length -ne 2) { $record.error='Malformed FOTA_RESULT'; break }
            $record.result_notifications += [ordered]@{
                updated=[int]$payload[0]; downloaded=[int]$payload[1];
                raw_hex=[Convert]::ToHexString($payload)
            }
            $record.apply_completed_notification=($payload[0] -eq 0 -and $payload[1] -eq 0)
        } elseif ($frame.Id -eq 190 -and $payload.Length -eq 3 -and $payload[0] -eq 1) {
            $word=[BitConverter]::ToUInt16($payload,1)
            if ($word -ne 0) { $record.error=('Late FOTA_UPDATE error 0x{0:X4}' -f $word) }
        } else {
            # Status/debug frames are already captured by the caller's Read-Frame.
            continue
        }
        if ($record.acknowledgements -ge 8) { $record.error='Final-ACK repetition budget exceeded'; break }
        try {
            $null = & $Acknowledge ([byte]$frame.Id)
            $record.acknowledgements++
            $null = & $OnEvent 'post_transfer_ack' @{id=[int]$frame.Id;payload_hex=[Convert]::ToHexString($payload)}
        } catch { $record.error=$_.Exception.Message; $record.connection_end='ack_error'; break }
    }
    $record.elapsed_ms=$watch.ElapsedMilliseconds
    if ($null -ne $record.error -and $record.connection_end -eq 'observation_timeout') {
        $record.connection_end='protocol_error'
    }
    return [pscustomobject]$record
}
