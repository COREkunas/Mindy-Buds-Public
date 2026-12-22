param([ValidateSet('Protect','Unprotect')][string]$Operation)
$ErrorActionPreference = 'Stop'
try {
    Add-Type -AssemblyName System.Security
    $line = [Console]::In.ReadLine()
    if ($null -eq $line -or $line.Length -gt 90000) { exit 2 }
    $inputBytes = [Convert]::FromBase64String($line)
    $entropy = [Text.Encoding]::UTF8.GetBytes('MindyBuds.account.v1')
    if ($Operation -eq 'Protect') {
        $result = [Security.Cryptography.ProtectedData]::Protect($inputBytes, $entropy, [Security.Cryptography.DataProtectionScope]::CurrentUser)
    } else {
        $result = [Security.Cryptography.ProtectedData]::Unprotect($inputBytes, $entropy, [Security.Cryptography.DataProtectionScope]::CurrentUser)
    }
    [Console]::Out.WriteLine([Convert]::ToBase64String($result))
    [Array]::Clear($inputBytes, 0, $inputBytes.Length)
    [Array]::Clear($result, 0, $result.Length)
} catch { [Console]::Error.WriteLine('Windows account protection failed.'); exit 3 }
