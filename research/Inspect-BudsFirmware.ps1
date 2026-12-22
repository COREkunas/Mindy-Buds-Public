param(
    [string]$FirmwarePath = (Join-Path $PSScriptRoot 'FOTA_R640XXU0AZD2.bin'),
    [string]$ReportPath = (Join-Path $PSScriptRoot 'firmware-analysis.json')
)

# Static analysis only: never executes firmware, opens Bluetooth, or writes to earbuds.
# FOTA container layout reference:
# https://github.com/timschneeb/GalaxyBudsClient/blob/master/GalaxyBudsClient/Model/Firmware/FirmwareBinary.cs
# https://github.com/timschneeb/GalaxyBudsClient/blob/master/GalaxyBudsClient/Model/Firmware/FirmwareSegment.cs
$ErrorActionPreference = 'Stop'
$firmwareBytes = [System.IO.File]::ReadAllBytes($FirmwarePath)
if ($firmwareBytes.Length -lt 16) { throw 'Truncated FOTA container.' }
$magic = [BitConverter]::ToUInt32($firmwareBytes, 0)
if ($magic -ne [Convert]::ToUInt32('CAFECAFE', 16)) { throw 'Unrecognized FOTA container magic.' }
$declaredSize = [BitConverter]::ToInt32($firmwareBytes, 4)
$segmentCount = [BitConverter]::ToInt32($firmwareBytes, 8)
if ($declaredSize -ne $firmwareBytes.Length) { throw 'Container size mismatch.' }
if ($segmentCount -lt 1 -or (12L + 16L * $segmentCount + 4) -gt $firmwareBytes.Length) {
    throw 'Invalid segment table.'
}
$segments = @(for ($i = 0; $i -lt $segmentCount; $i++) {
    $entryOffset = 12 + 16 * $i
    $position = [BitConverter]::ToInt32($firmwareBytes, $entryOffset + 8)
    $size = [BitConverter]::ToInt32($firmwareBytes, $entryOffset + 12)
    if ($position -lt (12 + 16 * $segmentCount) -or $size -lt 1 -or
        ([long]$position + $size) -gt ($firmwareBytes.Length - 4)) {
        throw "Segment $i extends outside the payload."
    }
    [ordered]@{
        id = [BitConverter]::ToInt32($firmwareBytes, $entryOffset)
        offset = $position
        bytes = $size
        declared_crc32 = ('{0:X8}' -f [BitConverter]::ToUInt32($firmwareBytes, $entryOffset + 4))
    }
})

$gitHasher = [System.Security.Cryptography.IncrementalHash]::CreateHash(
    [System.Security.Cryptography.HashAlgorithmName]::SHA1)
try {
    $gitHasher.AppendData([Text.Encoding]::ASCII.GetBytes("blob $($firmwareBytes.Length)`0"))
    $gitHasher.AppendData($firmwareBytes)
    $gitBlob = [Convert]::ToHexString($gitHasher.GetHashAndReset()).ToLowerInvariant()
} finally { $gitHasher.Dispose() }

$printable = [regex]::Matches([Text.Encoding]::ASCII.GetString($firmwareBytes), '[\x20-\x7e]{6,512}')
$patterns = [ordered]@{
    build = 'R640XX[A-Z0-9]+'
    audio_candidates = '(?i)(audio.{0,30}dump|dump.{0,30}(audio|pcm|sco)|pcm.{0,30}(dump|capture)|sco.{0,30}(dump|capture)|voice.{0,30}dump)'
    build_config = '^(CHIP|CPU|FLASH_SIZE|[A-Z0-9_]*(RAM|MEMORY|HEAP|SECURE_BOOT|SIGNATURE|OTA)[A-Z0-9_]*)=(0x[0-9A-Fa-f]+|[0-9]+|best[A-Za-z0-9_]+)$'
    boot_verification_candidates = '(?i)(secure[_ ]?boot|signature[_ ]?(verify|check)|verify[_ ]?(signature|rsa|ecdsa)|anti.?rollback)'
}
$evidence = [ordered]@{}
foreach ($label in $patterns.Keys) {
    $evidence[$label] = @($printable | Where-Object { $_.Value -match $patterns[$label] } |
        Select-Object -First 40 @{n='file_offset';e={$_.Index}}, @{n='text';e={$_.Value}})
}

$report = [ordered]@{
    analysis = 'Static inspection of a public firmware package; no device modification'
    source = 'https://github.com/timschneeb/galaxy-buds-firmware-archive/blob/main/R640/FOTA_R640XXU0AZD2.bin'
    file = [IO.Path]::GetFileName($FirmwarePath)
    bytes = $firmwareBytes.Length
    sha256 = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($firmwareBytes)).ToLowerInvariant()
    git_blob_sha1 = $gitBlob
    matches_archive_blob = ($gitBlob -eq 'e65385bc28f8397dc4cc725c971ac9e50863ba48')
    container_size_matches = ($declaredSize -eq $firmwareBytes.Length)
    segments = $segments
    crc_verification_performed = $false
    evidence = $evidence
    interpretation_limits = @(
        'Strings are research leads, not callable APIs or proof that code is active.'
        'FLASH_SIZE=0x2000000 denotes a 32 MiB build configuration, not measured free storage.'
        'CHIP=best1702 is an internal build identifier; mapping to retail silicon has not been established here.'
        'No matching secure-boot strings does not establish that signature verification is absent.'
        'A parseable OTA file and working stock updater do not establish acceptance of modified firmware.'
        'Live memory, audio-buffer access, recovery, radio coexistence, and battery impact are untested.'
    )
    illustrative_audio_budget = [ordered]@{
        raw_pcm = [ordered]@{sample_rate_hz=16000; bits_per_sample=16; directions=2; bytes_per_second=64000; decimal_mb_per_hour=230.4}
        compressed_target = [ordered]@{bits_per_second_total=64000; decimal_mb_per_hour=28.8; two_second_payload_buffer_bytes=16000; codec_support_verified=$false}
        note = 'Payload only. Headers, retries, codec working memory and system overhead are additional.'
    }
}
$report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $ReportPath -Encoding utf8
[ordered]@{ report=$ReportPath; bytes=$firmwareBytes.Length; git_blob_matches=$report.matches_archive_blob; segments=$segments } | ConvertTo-Json -Depth 5
