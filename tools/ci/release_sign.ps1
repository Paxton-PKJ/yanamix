[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('android', 'windows')][string]$Platform,
    [Parameter(Mandatory)][string]$Staging
)

$ErrorActionPreference = 'Stop'
# Every native exit code is checked explicitly, including verification commands.
function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Release signing tool failed: $([IO.Path]::GetFileName($Program)) ($LASTEXITCODE)" }
}
function Require-Secret([string]$Name) {
    if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($Name))) {
        throw "Required signing secret is missing: $Name"
    }
}
function Write-Receipt([string]$Target, [string]$Verification, [string[]]$CertificateSha256) {
    $directory = Join-Path $Staging $Target
    $extension = if ($Target -eq 'windows-portable') { '.zip' } elseif ($Target -eq 'windows-msi') { '.msi' } else { '.apk' }
    $file = Join-Path $directory "signed$extension"
    @{
        target = $Target
        sha256 = (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant()
        verification = $Verification
        certificate_sha256 = $CertificateSha256
    } | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $directory 'signature-verified.json') -Encoding utf8NoBOM
}

$Staging = (Resolve-Path -LiteralPath $Staging).Path
if ([string]::IsNullOrWhiteSpace($env:RUNNER_TEMP)) { throw 'RUNNER_TEMP is required for ephemeral signing material' }
$secretRoot = [IO.Path]::GetFullPath($env:RUNNER_TEMP).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
$secretDirectory = [IO.Path]::GetFullPath((Join-Path $secretRoot ([guid]::NewGuid().ToString())))
if (!$secretDirectory.StartsWith($secretRoot, [StringComparison]::OrdinalIgnoreCase)) { throw 'Signing material path escaped RUNNER_TEMP' }
$null = New-Item -ItemType Directory -Path $secretDirectory
$importedThumbprints = @()
try {
    if ($Platform -eq 'android') {
        foreach ($name in @('ANDROID_KEYSTORE_BASE64', 'ANDROID_KEYSTORE_PASSWORD', 'ANDROID_KEY_ALIAS', 'ANDROID_KEY_PASSWORD')) {
            Require-Secret $name
        }
        if ([string]::IsNullOrWhiteSpace($env:ANDROID_HOME)) { throw 'ANDROID_HOME is required for signing tools' }
        $buildTools = Get-ChildItem -LiteralPath (Join-Path $env:ANDROID_HOME 'build-tools') -Directory |
            Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' } |
            Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
        if ($null -eq $buildTools) { throw 'Android SDK build-tools are not installed' }
        $zipalign = Join-Path $buildTools.FullName 'zipalign.exe'
        $apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
        if (!(Test-Path -LiteralPath $zipalign) -or !(Test-Path -LiteralPath $apksigner)) { throw 'Android signing tools are missing' }
        $keystore = Join-Path $secretDirectory 'release.keystore'
        [IO.File]::WriteAllBytes($keystore, [Convert]::FromBase64String($env:ANDROID_KEYSTORE_BASE64))
        foreach ($target in @('android-mobile', 'android-tv')) {
            $directory = Join-Path $Staging $target
            $unsigned = Join-Path $directory 'unsigned.apk'
            $aligned = Join-Path $directory 'aligned.apk'
            $signed = Join-Path $directory 'signed.apk'
            # Android supports 16 KiB memory pages; preserve native-library alignment.
            Invoke-Checked $zipalign @('-P', '16', '-f', '4', $unsigned, $aligned)
            Invoke-Checked $apksigner @('sign', '--ks', $keystore, '--ks-key-alias', $env:ANDROID_KEY_ALIAS,
                '--ks-pass', 'env:ANDROID_KEYSTORE_PASSWORD', '--key-pass', 'env:ANDROID_KEY_PASSWORD', '--out', $signed, $aligned)
            $verification = @(Invoke-Checked $apksigner @('verify', '--verbose', '--print-certs', $signed))
            Write-Output $verification
            $fingerprints = @([regex]::Matches(($verification -join "`n"), 'Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})') |
                ForEach-Object { $_.Groups[1].Value.ToLowerInvariant() })
            if ($fingerprints.Count -eq 0) { throw 'apksigner did not report the signing certificate fingerprint' }
            Invoke-Checked $zipalign @('-c', '-P', '16', '4', $signed)
            Write-Receipt $target 'apksigner verify --verbose --print-certs; zipalign -c -P 16 4' $fingerprints
        }
    } else {
        foreach ($name in @('WINDOWS_CERTIFICATE_BASE64', 'WINDOWS_CERTIFICATE_PASSWORD')) { Require-Secret $name }
        $kits = Join-Path ${env:ProgramFiles(x86)} 'Windows Kits/10/bin'
        $sdk = Get-ChildItem -LiteralPath $kits -Directory |
            Where-Object { $_.Name -match '^\d+\.\d+\.\d+\.\d+$' -and (Test-Path -LiteralPath (Join-Path $_.FullName 'x64/signtool.exe')) } |
            Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
        if ($null -eq $sdk) { throw 'Windows SDK signtool is not installed' }
        $signtool = Join-Path $sdk.FullName 'x64/signtool.exe'
        $pfx = Join-Path $secretDirectory 'release.pfx'
        [IO.File]::WriteAllBytes($pfx, [Convert]::FromBase64String($env:WINDOWS_CERTIFICATE_BASE64))
        $password = ConvertTo-SecureString -String $env:WINDOWS_CERTIFICATE_PASSWORD -AsPlainText -Force
        $certificates = @(Import-PfxCertificate -FilePath $pfx -Password $password -CertStoreLocation 'Cert:\CurrentUser\My')
        $importedThumbprints = @($certificates | ForEach-Object { $_.Thumbprint })
        $signingCertificates = @($certificates | Where-Object { $_.HasPrivateKey })
        if ($signingCertificates.Count -ne 1) { throw 'PFX must contain exactly one signing certificate with a private key' }
        $thumbprint = $signingCertificates[0].Thumbprint
        $fingerprints = @($signingCertificates[0].GetCertHashString([Security.Cryptography.HashAlgorithmName]::SHA256).ToLowerInvariant())
        $directory = Join-Path $Staging 'windows-msi'
        $msi = Join-Path $directory 'signed.msi'
        Copy-Item -LiteralPath (Join-Path $directory 'unsigned.msi') -Destination $msi
        $portable = Join-Path (Join-Path $Staging 'windows-portable') 'portable'
        $launchers = @(Get-ChildItem -LiteralPath $portable -File -Recurse -Filter 'me.paxton.yanamix.exe')
        if ($launchers.Count -ne 1) { throw 'Portable launcher must be unambiguous' }
        foreach ($file in @($msi, $launchers[0].FullName)) {
            Invoke-Checked $signtool @('sign', '/sha1', $thumbprint, '/s', 'My', '/fd', 'SHA256',
                '/tr', 'https://timestamp.digicert.com', '/td', 'SHA256', $file)
            Invoke-Checked $signtool @('verify', '/pa', '/all', '/v', $file)
        }
        # Python handles ZIP files without Compress-Archive's hidden-file omissions.
        Invoke-Checked 'python' @('tools/ci/release_tools.py', 'repack', '--staging', $Staging)
        Write-Receipt 'windows-msi' 'signtool verify /pa /all /v; RFC3161 SHA256 timestamp' $fingerprints
        Write-Receipt 'windows-portable' 'me.paxton.yanamix.exe: signtool verify /pa /all /v; RFC3161 SHA256 timestamp' $fingerprints
    }
} finally {
    try {
        foreach ($thumbprint in $importedThumbprints) {
            Remove-Item -LiteralPath "Cert:\CurrentUser\My\$thumbprint" -DeleteKey -ErrorAction Stop
        }
    } finally {
        if (Test-Path -LiteralPath $secretDirectory) {
            $resolvedSecretDirectory = (Resolve-Path -LiteralPath $secretDirectory).Path
            if (!$resolvedSecretDirectory.StartsWith($secretRoot, [StringComparison]::OrdinalIgnoreCase) -or $resolvedSecretDirectory -ne $secretDirectory) {
                throw 'Refusing cleanup outside the original signing material directory'
            }
            Remove-Item -LiteralPath $resolvedSecretDirectory -Recurse -Force
        }
    }
}
