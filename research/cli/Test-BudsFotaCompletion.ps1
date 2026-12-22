$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
. (Join-Path $PSScriptRoot 'Observe-BudsFotaCompletion.ps1')
function Assert($Condition,[string]$Message) {if(-not $Condition){throw $Message}}
function Frame($Id,[byte[]]$Payload) {[pscustomobject]@{Id=$Id;Payload=$Payload}}
function Simulate([object[]]$Frames) {
    $items=[Collections.Generic.Queue[object]]::new()
    foreach($frame in $Frames){$items.Enqueue($frame)}
    $acks=[Collections.Generic.List[int]]::new()
    $read={param($wait) if($items.Count){return $items.Dequeue()};throw [IO.EndOfStreamException]::new('simulated peer close')}.GetNewClosure()
    $ack={param($id) $acks.Add([int]$id)}.GetNewClosure()
    $result=Receive-BudsFotaCompletion -ReadFrame $read -Acknowledge $ack -OnEvent {} -Seconds 1
    [pscustomobject]@{result=$result;acks=$acks.ToArray()}
}
$complete=Simulate @((Frame 190 @(1,0,0)),(Frame 185 @(0,0)))
Assert ($complete.result.connection_end -eq 'peer_closed') 'Peer close was not identified'
Assert (($complete.acks -join ',') -eq '190,185') 'Final confirmations were not acknowledged'
Assert $complete.result.apply_completed_notification 'Successful apply notification was lost'
Assert (-not $complete.result.boot_verified) 'Notifications must not prove boot'
$incomplete=Simulate @((Frame 185 @(1,0)))
Assert (-not $incomplete.result.apply_completed_notification) 'Downloaded-only result was reported as applied'
Assert ($incomplete.result.result_notifications[0].updated -eq 1) 'Updated flag mapping incorrect'
$bad=Simulate @((Frame 185 @(0)))
Assert ($bad.result.connection_end -eq 'protocol_error' -and $bad.acks.Count -eq 0) 'Malformed result acknowledged'
$unexpected=Simulate @((Frame 189 @(0,0,0,0,1)))
Assert ($unexpected.acks.Count -eq 0) 'Observer responded to a new download request'
$lateError=Simulate @((Frame 190 @(1,4,16)))
Assert ($lateError.result.error -like '*0x1004*') 'Late 16-bit device error lost'
$repeat=Simulate @(1..9 | ForEach-Object {Frame 190 @(1,0,0)})
Assert ($repeat.acks.Count -eq 8 -and $repeat.result.error -like '*budget*') 'ACK budget not enforced'
$idle=Receive-BudsFotaCompletion -ReadFrame {param($wait) Start-Sleep -Milliseconds 10;return $null} -Acknowledge {throw 'unexpected ACK'} -OnEvent {} -Seconds 1
Assert ($idle.connection_end -eq 'observation_timeout' -and $idle.elapsed_ms -ge 1000) 'Observer closes without waiting'
Assert (-not $idle.apply_completed_notification -and -not $idle.boot_verified) 'Timeout reported as success'
Write-Output 'PASS: 7 final-ACK observation scenarios. No device accessed.'
