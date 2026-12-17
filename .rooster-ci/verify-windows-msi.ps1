param(
    [Parameter(Mandatory)][string]$Path,
    [Parameter(Mandatory)][ValidateNotNullOrWhiteSpace()][string]$Publisher
)
$ErrorActionPreference = 'Stop'
$file = Get-Item -LiteralPath $Path
if ($file.Extension -ne '.msi' -or $file.PSIsContainer) { throw 'Expected an MSI file.' }

$signature = Get-AuthenticodeSignature -LiteralPath $file.FullName
if ($signature.Status -ne 'Valid' -or $signature.SignatureType -ne 'Authenticode') {
    throw "Invalid MSI signature ($($signature.Status))."
}
if (-not $signature.TimeStamperCertificate) { throw 'Missing signature timestamp.' }
$actual = $signature.SignerCertificate.GetNameInfo('SimpleName', $false)
if ($actual -cne $Publisher) { throw "Unexpected MSI publisher '$actual'." }

$tool = Get-ChildItem -Path "${env:ProgramFiles(x86)}\Windows Kits\10\bin\*\x64\signtool.exe" |
    Sort-Object { [version]$_.Directory.Parent.Name } -Descending | Select-Object -First 1
if (-not $tool) { throw 'Windows SDK SignTool is required.' }
& $tool.FullName verify /pa /all /tw $file.FullName
if ($LASTEXITCODE -ne 0) { throw 'SignTool verification failed or emitted a warning.' }

$hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $file.FullName).Hash
$summary = "Verified $($file.Name) | Publisher $actual | SHA-256 $hash"
Write-Output $summary
if ($env:GITHUB_STEP_SUMMARY) { Add-Content -LiteralPath $env:GITHUB_STEP_SUMMARY -Value $summary }
