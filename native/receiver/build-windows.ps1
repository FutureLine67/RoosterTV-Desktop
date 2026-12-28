param([switch]$InstallToolchain)
$ErrorActionPreference = 'Stop'
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$buildRoot = Join-Path $repoRoot 'build/native-receiver'
New-Item -ItemType Directory -Path $buildRoot -Force | Out-Null

function Get-VerifiedFile([string]$Url, [string]$Path, [string]$Sha256) {
    if (-not (Test-Path -LiteralPath $Path)) {
        Invoke-WebRequest -Uri $Url -OutFile $Path
    }
    if ((Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -ne $Sha256) {
        throw "SHA-256 mismatch for $Path; refusing to build."
    }
}

$baseArchive = Join-Path $buildRoot 'msys2-base.tar.xz'
$baseHash = '620B0200A73AB6D1496D3767293F13EEB7DF3E9B2FA4976E8BC6FC22627768DF'
$bash = Join-Path $buildRoot 'msys64/usr/bin/bash.exe'
if (-not (Test-Path -LiteralPath $bash)) {
    # The nightly URL can change; the pinned hash deliberately fails closed.
    # Keep the verified archive with the build inputs for exact reproduction.
    Get-VerifiedFile 'https://github.com/msys2/msys2-installer/releases/download/nightly-x86_64/msys2-base-x86_64-latest.tar.xz' $baseArchive $baseHash
    & tar.exe -xf $baseArchive -C $buildRoot
    if ($LASTEXITCODE) { throw 'MSYS2 extraction failed.' }
}

$sourceArchive = Join-Path $buildRoot 'uxplay-v1.73.7.tar.gz'
Get-VerifiedFile 'https://github.com/FDH2/UxPlay/archive/refs/tags/v1.73.7.tar.gz' $sourceArchive '65FEB8732DE666A7161A9E562AA603A7F5FE0EBB890C2A30C5E1A9C85C76309F'
if (-not (Test-Path (Join-Path $buildRoot 'UxPlay-1.73.7/CMakeLists.txt'))) {
    & tar.exe -xf $sourceArchive -C $buildRoot
    if ($LASTEXITCODE) { throw 'UxPlay extraction failed.' }
}

$windowsArchive = Join-Path $buildRoot 'uxplay-windows.zip'
Get-VerifiedFile 'https://github.com/leapbtw/uxplay-windows/releases/download/2.0.0.1736/uxplay-windows.zip' $windowsArchive '9D3A51C15FC9DB857351195E7EB7BBB21700D9AE25D936A54BCF8536B62CCA18'
if (-not (Test-Path (Join-Path $buildRoot 'runtime/dnssd.dll'))) {
    Expand-Archive -LiteralPath $windowsArchive -DestinationPath (Join-Path $buildRoot 'runtime')
}
New-Item -ItemType Directory -Path (Join-Path $buildRoot 'bonjour/Include'),(Join-Path $buildRoot 'bonjour/Lib/x64') -Force | Out-Null
Get-VerifiedFile 'https://raw.githubusercontent.com/apple-oss-distributions/mDNSResponder/641cdf73ef46e1824895cbc44ad8ac7647da2479/mDNSShared/dns_sd.h' (Join-Path $buildRoot 'bonjour/Include/dns_sd.h') '5D0CA50F207F6EB02E09D743F9B65D2ADE65E8F81862DCD3703845B4FE87A9C1'
& python (Join-Path $PSScriptRoot 'pe_dependencies.py') (Join-Path $buildRoot 'runtime/dnssd.dll') exports | Set-Content -Encoding ascii (Join-Path $buildRoot 'bonjour/dnssd.def')
if ($LASTEXITCODE) { throw 'DNS-SD import definition generation failed.' }

$env:MSYSTEM = 'UCRT64'
$env:CHERE_INVOKING = '1'
if ($InstallToolchain) {
    & $bash -lc 'pacman -Sy --noconfirm --needed mingw-w64-ucrt-x86_64-toolchain mingw-w64-ucrt-x86_64-cmake mingw-w64-ucrt-x86_64-ninja mingw-w64-ucrt-x86_64-libplist mingw-w64-ucrt-x86_64-gstreamer mingw-w64-ucrt-x86_64-gst-plugins-base mingw-w64-ucrt-x86_64-gst-plugins-good mingw-w64-ucrt-x86_64-gst-plugins-bad mingw-w64-ucrt-x86_64-gst-libav mingw-w64-ucrt-x86_64-openssl'
    if ($LASTEXITCODE) { throw 'Native dependency installation failed.' }
}
Push-Location $repoRoot
try {
    & $bash native/receiver/build-windows.sh
    if ($LASTEXITCODE) { throw 'UxPlay CLI build failed.' }
    & python (Join-Path $PSScriptRoot 'package_windows.py')
    if ($LASTEXITCODE) { throw 'Native receiver packaging failed.' }
    & (Join-Path $PSScriptRoot 'prepare-runtime.ps1')
} finally {
    Pop-Location
}
