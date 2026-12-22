param([string]$Release='')
$ErrorActionPreference='Stop'
$workspacePath=Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if(-not $Release){$latestRelease=Get-Content -LiteralPath (Join-Path $workspacePath 'apps/releases/windows-latest.json') -Raw | ConvertFrom-Json; $Release=Split-Path -Leaf $latestRelease.folder}
if($Release -notmatch '^MindyBuds-Windows-[a-f0-9]{8}$'){throw 'Invalid release name'}
$executable=Join-Path $workspacePath "apps/releases/$Release/MindyBuds.exe"
if(-not (Test-Path -LiteralPath $executable)){throw 'Packaged receiver missing'}
$outputParent=Join-Path $workspacePath 'research/call-audio/overnight-20261112'
$runFolder=Join-Path $outputParent ('packaged-test-'+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $runFolder | Out-Null
$results=@()
foreach($profile in @('R011','R012','R013','R014','R015')){
    $profilePath=Join-Path $workspacePath ('research/call-audio/'+$profile.ToLowerInvariant())
    $source=Join-Path $profilePath 'synthetic-native-path.bca'
    $destination=Join-Path $runFolder $profile
    $arguments='--convert-bca "'+$source+'" "'+$destination+'"'
    $process=Start-Process -FilePath $executable -ArgumentList $arguments -WindowStyle Hidden -Wait -PassThru
    if($process.ExitCode -ne 0){throw "Packaged conversion failed: $profile / $($process.ExitCode)"}
    foreach($direction in @(0,1)){
        $wavName=if($direction -eq 0){'local.wav'}else{'remote.wav'}
        $actual=[IO.File]::ReadAllBytes((Join-Path $destination $wavName))
        if($profile -eq 'R011'){
            $expected=[IO.File]::ReadAllBytes((Join-Path $profilePath "synthetic-decoded-$direction.pcm"))
            $actual=$actual[44..($actual.Length-1)]
        }else{$expected=[IO.File]::ReadAllBytes((Join-Path $profilePath "synthetic-$direction.wav"))}
        if([Convert]::ToBase64String($actual) -cne [Convert]::ToBase64String($expected)){throw "PCM mismatch: $profile / $direction"}
    }
    $metadata=Get-Content -LiteralPath (Join-Path $destination 'capture.json') -Raw | ConvertFrom-Json
    if($metadata.partial){throw "Unexpected partial audio: $profile"}
    $results+=@{profile=$profile;folder=$destination;sha256=(Get-FileHash -LiteralPath (Join-Path $destination 'call.wav') -Algorithm SHA256).Hash.ToLowerInvariant();pcm_bit_exact=$true;partial=$false;frames=$metadata.frames}
}
$report=@{release=$Release;hardware_accessed=$false;fixture_origin='Compiled ARM; synthetic input';results=$results}
$report | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $outputParent 'packaged-receiver-verification.json') -Encoding utf8
$report | ConvertTo-Json -Depth 5
