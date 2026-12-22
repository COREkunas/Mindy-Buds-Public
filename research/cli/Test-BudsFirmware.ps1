param([string]$Image=(Join-Path $PSScriptRoot '..\offline-probe\R640XXU0AZD2-labprobe-OFFLINE-UNVERIFIED.candidate.bin'))
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
Add-Type -Path (Join-Path $PSScriptRoot 'BudsTransport.cs')
Add-Type -Path (Join-Path $PSScriptRoot 'BudsFotaImage.cs')
function Assert($Value,[string]$Message) {if(-not $Value){throw $Message}}
$path=$Image
$source=[IO.File]::ReadAllBytes($path)
$fw=[BudsResearch.FotaImage]::new($source)
$tableHex=switch($fw.Profile){
    'name-LAB002' {'1EAF24A3010630DA88001EAF24A3'}
    'labprobe-001' {'9059D471010630DA88009059D471'}
    'stock-AZD2-control' {'7F49E88B010630DA88007F49E88B'}
    'dashboard-D003' {'9E36D047010630DA88009E36D047'}
    'instruction-I004' {'4B439688010630DA88004B439688'}
    'audio-state-R005' {'9BB710B6010630DA88009BB710B6'}
    'sco-buffers-R007' {'4ECFAA8C010630DA88004ECFAA8C'}
    'call-audio-R008-experimental' {'C828DE3D010630DA8800C828DE3D'}
    'call-audio-R009-experimental' {'9A2244E7010630DA88009A2244E7'}
    'call-audio-R010-experimental' {'27C6504C010630DA880027C6504C'}
    'call-audio-R011-experimental' {'9DD09DAF010630DA88009DD09DAF'}
    'call-audio-R012-experimental' {'CF69D72D010630DA8800CF69D72D'}
    'call-audio-R013-experimental' {'1838D0A4010630DA88001838D0A4'}
    'call-audio-R014-experimental' {'59DD9B6B010630DA880059DD9B6B'}
    'call-audio-R018-experimental' {'966B16B1010630DA8800966B16B1'}
    'call-audio-R017-experimental' {'934E5B83010630DA8800934E5B83'}
    'call-audio-R016-experimental' {'BB0871CB010630DA8800BB0871CB'}
    'call-audio-R015-experimental' {'E1BB3E03010630DA8800E1BB3E03'}
    default {throw 'Unknown test profile'}
}
Assert ([Convert]::ToHexString($fw.Table()) -eq $tableHex) 'Firmware session metadata'
$packet=[BudsResearch.Protocol]::EncodeFirmware(187,$fw.Table())
Assert ($packet[1] -eq 17 -and $packet[2] -eq 0 -and $packet[3] -eq 187) 'Session request frame'
$control=[BudsResearch.Protocol]::EncodeFirmware(188,[byte[]]@(0,138,2))
Assert ($control[1] -eq 6 -and $control[2] -eq 16) 'Control response flag and length'
$rebuilt=[byte[]]::new([BudsResearch.FotaImage]::SegmentSize)
$frames=0
for($offset=0;$offset -lt $rebuilt.Length;$offset+=650) {
    $fragment=$fw.Fragment($offset,650)
    $raw=[BudsResearch.Protocol]::EncodeFirmware(189,$fragment)
    $parser=[BudsResearch.Parser]::new()
    $decoded=$parser.Feed($raw)
    Assert ($decoded.Length -eq 1 -and $decoded[0].Id -eq 189 -and ($decoded[0].Header -band 0x3000) -eq 0x3000) 'Data response/fragment flags'
    $h=[BitConverter]::ToUInt32($decoded[0].Payload,0)
    Assert (($h -band 0x7fffffff) -eq $offset) 'Fragment offset'
    $last=($offset+$fragment.Length-4 -eq $rebuilt.Length)
    Assert ((($h -band 0x80000000) -eq 0) -eq $last) 'Last fragment high-bit semantics'
    [Array]::Copy($decoded[0].Payload,4,$rebuilt,$offset,$fragment.Length-4)
    $frames++
}
$expected=[byte[]]::new($rebuilt.Length)
[Array]::Copy($source,28,$expected,0,$expected.Length)
$hash=[Security.Cryptography.SHA256]::Create()
Assert ([Convert]::ToHexString($hash.ComputeHash($rebuilt)) -eq [Convert]::ToHexString($hash.ComputeHash($expected))) 'Full transmitted segment reconstructs exact file bytes'
foreach($id in @(48,80,82,83,168,176,186)) {
    $blocked=$false
    try{$null=[BudsResearch.Protocol]::EncodeFirmware($id,[byte[]]@(1))}catch{$blocked=$true}
    Assert $blocked ('Unrelated command rejected: '+$id)
}
$bad=[byte[]]$source.Clone();$bad[537478]=$bad[537478] -bxor 1
$blocked=$false
try{$null=[BudsResearch.FotaImage]::new($bad)}catch{$blocked=$true}
Assert $blocked 'Different image rejected before a connection'
foreach($v in @(-1,8968752)) {
    $blocked=$false;try{$null=$fw.Fragment($v,650)}catch{$blocked=$true};Assert $blocked 'Out-of-range fragment rejected'
}
$psErrors=$null;$psTokens=$null
$null=[Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot 'Invoke-BudsFirmware.ps1'),[ref]$psTokens,[ref]$psErrors)
Assert ($psErrors.Count -eq 0) 'Uploader PowerShell syntax'
Write-Output ('PASS: {0} frames reconstruct all {1} segment bytes; CRC framing, flags, last fragment, metadata, hash and bounds checks passed. No device accessed.' -f $frames,$rebuilt.Length)
