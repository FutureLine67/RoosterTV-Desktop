$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$buildRoot = Join-Path $repoRoot 'build/native-receiver'
$archive = Join-Path $buildRoot 'windows-x64.zip'
$hashFile = Join-Path $buildRoot 'windows-x64.sha256'
if (-not (Test-Path -LiteralPath $archive) -or -not (Test-Path -LiteralPath $hashFile)) {
    throw 'Build the native receiver first with native/receiver/build-windows.ps1.'
}
$expected = (Get-Content -LiteralPath $hashFile -Raw).Trim()
if ($expected -notmatch '^[a-fA-F0-9]{64}$' -or (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $expected) {
    throw 'Native receiver archive checksum does not match its manifest.'
}
$resources = Join-Path $repoRoot 'composeApp/src/desktopMain/resources/native-receiver'
New-Item -ItemType Directory -Path $resources -Force | Out-Null
Copy-Item -LiteralPath $archive -Destination (Join-Path $resources 'windows-x64.zip') -Force
Set-Content -LiteralPath (Join-Path $resources 'windows-x64.zip.sha256') -Value $expected.ToLowerInvariant() -Encoding ascii
Write-Output "Prepared native AirPlay receiver resources ($expected)."
