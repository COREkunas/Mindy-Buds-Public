$ErrorActionPreference = 'Stop'
if (-not ('BudsResearch.Protocol' -as [type])) { Add-Type -Path (Join-Path $PSScriptRoot 'BudsTransport.cs') }
function Assert($Condition, $Message) { if (-not $Condition) { throw $Message } }
Assert ([BudsResearch.Protocol]::Crc([Text.Encoding]::ASCII.GetBytes('123456789')) -eq 0x31C3) 'CRC-16/XMODEM check vector'
Assert ([BudsResearch.Rfcomm]::AddressStructSize -eq 30) 'Windows packed SOCKADDR_BTH ABI'
$a = [BudsResearch.Protocol]::Encode(36, [byte[]]@())
$b = [BudsResearch.Protocol]::Encode(52, [byte[]]@(0))
$p = [BudsResearch.Parser]::new()
Assert ($p.Feed([byte[]]@(1,2,3,0xFD)).Length -eq 0) 'Split start retained'
$rest = [byte[]]($a[1..($a.Length-1)] + $b)
$frames = $p.Feed($rest)
Assert ($frames.Length -eq 2 -and $frames[0].Id -eq 36 -and $frames[1].Id -eq 52) 'Split and coalesced stream parsing'
Assert ($p.DiscardedBytes -eq 3 -and $p.PendingBytes -eq 0) 'Noise removal'
$bad = [byte[]]$a.Clone(); $bad[4] = $bad[4] -bxor 1
$p = [BudsResearch.Parser]::new()
$frames = $p.Feed([byte[]]($bad+$b))
Assert ($frames.Length -eq 1 -and $frames[0].Id -eq 52 -and $p.RejectedCandidates -eq 1) 'CRC rejection with resynchronization'
$p = [BudsResearch.Parser]::new()
$frames = $p.Feed([byte[]](@(0xFD,0,0)+$a))
Assert ($frames.Length -eq 1 -and $p.RejectedCandidates -eq 1) 'Invalid length rejected'
$p = [BudsResearch.Parser]::new()
$count=0
foreach ($v in $b) { $count += $p.Feed([byte[]]@($v)).Length }
Assert ($count -eq 1) 'Every-byte fragmentation'
$flagged = [byte[]]$a.Clone(); $flagged[2] = 0xD4
$p = [BudsResearch.Parser]::new()
$frames = $p.Feed($flagged)
Assert ($frames.Length -eq 1 -and $frames[0].Header -eq 0xD403) 'Observed AZA9 upper header flags preserved'
foreach ($id in @(48,61,80,82,83,86,168,176,216)) {
    $blocked=$false
    try { $null=[BudsResearch.Protocol]::Encode($id,[byte[]]@()) } catch { $blocked=$true }
    Assert $blocked "Out-of-scope command $id must be blocked"
}
$blocked=$false
try { $null=[BudsResearch.Protocol]::Encode(19,[Text.Encoding]::ASCII.GetBytes('AD00')) } catch { $blocked=$true }
Assert $blocked 'Unknown audio test command blocked'
foreach($property in @(0x7f30,0x7f34,0x7f35)) {
    $encoded=[BudsResearch.Protocol]::EncodeSmepRead($property)
    Assert ($encoded.Length -eq 10 -and $encoded[0] -eq 0xfc -and $encoded[9] -eq 0xcc -and [BitConverter]::ToUInt16($encoded,5) -eq $property) 'Bounded read-only capture diagnostic'
    Assert ([BudsResearch.Protocol]::Crc([byte[]]$encoded[3..6]) -eq [BitConverter]::ToUInt16($encoded,7)) 'Diagnostic CRC'
}
foreach($property in @(0x7f31,0x7f32,0x7f33,0x7f36)) {
    $blocked=$false
    try{$null=[BudsResearch.Protocol]::EncodeSmepRead($property)}catch{$blocked=$true}
    Assert $blocked 'Read-only diagnostic encoder cannot start recording or send session commands'
}
Write-Output 'PASS: CRC, native ABI, framing, split/coalesced reads, noise, bad CRC, malformed length, command allowlist.'
