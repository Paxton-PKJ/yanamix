[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('android', 'windows')][string]$Platform,
    [Parameter(Mandatory)][string]$Staging,
    [ValidateSet('official', 'nightly')][string]$Channel = 'official'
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
function Get-ExpectedFingerprint([string]$Name) {
    $value = [Environment]::GetEnvironmentVariable($Name)
    if ($value -cnotmatch '\A[0-9a-fA-F]{64}\z') { throw "Expected certificate SHA256 must be 64 hexadecimal characters: $Name" }
    return $value.ToLowerInvariant()
}
function Confirm-Fingerprint([string[]]$Actual, [string]$Expected) {
    if ($Actual.Count -ne 1 -or $Actual[0] -cne $Expected) { throw 'Signing certificate does not match the expected SHA256 fingerprint' }
}
function Confirm-WindowsSignature([string]$File, [string]$Expected) {
    $signature = Get-AuthenticodeSignature -LiteralPath $File
    if ($signature.Status -ne 'Valid' -or $null -eq $signature.SignerCertificate) {
        throw 'Windows Authenticode signature is not valid'
    }
    Confirm-Fingerprint @($signature.SignerCertificate.GetCertHashString([Security.Cryptography.HashAlgorithmName]::SHA256).ToLowerInvariant()) $Expected
    if ($null -eq $signature.TimeStamperCertificate) { throw 'Windows signature must have an RFC3161 timestamp' }
}
function Read-PfxIdentity([string]$File, [securestring]$Password) {
    $certificates = [Security.Cryptography.X509Certificates.X509Certificate2Collection]::new()
    try {
        $certificates.Import($File, $Password, [Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)
        $privateCertificates = @($certificates | Where-Object { $_.HasPrivateKey })
        if ($privateCertificates.Count -ne 1) { throw 'PFX must contain exactly one signing certificate with a private key' }
        return @{
            fingerprint = $privateCertificates[0].GetCertHashString([Security.Cryptography.HashAlgorithmName]::SHA256).ToLowerInvariant()
            thumbprints = @($certificates | ForEach-Object { $_.Thumbprint } | Select-Object -Unique)
        }
    } finally {
        foreach ($certificate in $certificates) { $certificate.Dispose() }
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

if ($Channel -eq 'nightly' -and $Platform -ne 'android') { throw 'Nightly signing only supports Android' }
$Staging = (Resolve-Path -LiteralPath $Staging).Path
if ([string]::IsNullOrWhiteSpace($env:RUNNER_TEMP)) { throw 'RUNNER_TEMP is required for ephemeral signing material' }
$secretRoot = [IO.Path]::GetFullPath($env:RUNNER_TEMP).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
$secretDirectory = [IO.Path]::GetFullPath((Join-Path $secretRoot ([guid]::NewGuid().ToString())))
if (!$secretDirectory.StartsWith($secretRoot, [StringComparison]::OrdinalIgnoreCase)) { throw 'Signing material path escaped RUNNER_TEMP' }
$null = New-Item -ItemType Directory -Path $secretDirectory
$importedThumbprints = @()
try {
    if ($Platform -eq 'android') {
        # Select one environment namespace; never fall back to the official key.
        $prefix = if ($Channel -eq 'nightly') { 'NIGHTLY_ANDROID' } else { 'ANDROID' }
        foreach ($name in @("${prefix}_KEYSTORE_BASE64", "${prefix}_KEYSTORE_PASSWORD", "${prefix}_KEY_ALIAS", "${prefix}_KEY_PASSWORD")) {
            Require-Secret $name
        }
        $expectedFingerprint = Get-ExpectedFingerprint "${prefix}_CERT_SHA256"
        if ([string]::IsNullOrWhiteSpace($env:ANDROID_HOME)) { throw 'ANDROID_HOME is required for signing tools' }
        $buildTools = Get-ChildItem -LiteralPath (Join-Path $env:ANDROID_HOME 'build-tools') -Directory |
            Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' } |
            Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
        if ($null -eq $buildTools) { throw 'Android SDK build-tools are not installed' }
        $zipalign = Join-Path $buildTools.FullName 'zipalign.exe'
        $apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
        if (!(Test-Path -LiteralPath $zipalign) -or !(Test-Path -LiteralPath $apksigner)) { throw 'Android signing tools are missing' }
        $keystore = Join-Path $secretDirectory 'release.keystore'
        [IO.File]::WriteAllBytes($keystore, [Convert]::FromBase64String([Environment]::GetEnvironmentVariable("${prefix}_KEYSTORE_BASE64")))
        foreach ($target in @('android-mobile', 'android-tv')) {
            $directory = Join-Path $Staging $target
            $unsigned = Join-Path $directory 'unsigned.apk'
            $aligned = Join-Path $directory 'aligned.apk'
            $signed = Join-Path $directory 'signed.apk'
            # Android supports 16 KiB memory pages; preserve native-library alignment.
            Invoke-Checked $zipalign @('-P', '16', '-f', '4', $unsigned, $aligned)
            Invoke-Checked $apksigner @('sign', '--ks', $keystore, '--ks-key-alias', [Environment]::GetEnvironmentVariable("${prefix}_KEY_ALIAS"),
                '--ks-pass', "env:${prefix}_KEYSTORE_PASSWORD", '--key-pass', "env:${prefix}_KEY_PASSWORD", '--out', $signed, $aligned)
            $verification = @(Invoke-Checked $apksigner @('verify', '--verbose', '--print-certs', $signed))
            Write-Output $verification
            $report = $verification -join "`n"
            if ($report -cnotmatch '(?m)^Number of signers: 1\r?$') { throw 'Expected exactly one APK signer' }
            # Build Tools may label the single certificate by signer number or APK signing scheme.
            $fingerprints = @([regex]::Matches($report, '(?m)^(?:Signer #1|V[0-9]+(?:\.[0-9]+)? Signer:) certificate SHA-256 digest: ([0-9a-fA-F]{64})\r?$') |
                ForEach-Object { $_.Groups[1].Value.ToLowerInvariant() })
            Confirm-Fingerprint $fingerprints $expectedFingerprint
            Invoke-Checked $zipalign @('-c', '-P', '16', '4', $signed)
            Write-Receipt $target 'apksigner verify --verbose --print-certs; zipalign -c -P 16 4' $fingerprints
        }
    } else {
        foreach ($name in @('WINDOWS_CERTIFICATE_BASE64', 'WINDOWS_CERTIFICATE_PASSWORD')) { Require-Secret $name }
        $expectedFingerprint = Get-ExpectedFingerprint 'WINDOWS_CERT_SHA256'
        $kits = Join-Path ${env:ProgramFiles(x86)} 'Windows Kits/10/bin'
        $sdk = Get-ChildItem -LiteralPath $kits -Directory |
            Where-Object { $_.Name -match '^\d+\.\d+\.\d+\.\d+$' -and (Test-Path -LiteralPath (Join-Path $_.FullName 'x64/signtool.exe')) } |
            Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
        if ($null -eq $sdk) { throw 'Windows SDK signtool is not installed' }
        $signtool = Join-Path $sdk.FullName 'x64/signtool.exe'
        $pfx = Join-Path $secretDirectory 'release.pfx'
        [IO.File]::WriteAllBytes($pfx, [Convert]::FromBase64String($env:WINDOWS_CERTIFICATE_BASE64))
        $password = ConvertTo-SecureString -String $env:WINDOWS_CERTIFICATE_PASSWORD -AsPlainText -Force
        # Inspect the PFX with ephemeral keys before touching the shared user store.
        # A matching pre-existing certificate/key must never be imported or deleted.
        $pfxIdentity = Read-PfxIdentity $pfx $password
        Confirm-Fingerprint @($pfxIdentity.fingerprint) $expectedFingerprint
        foreach ($thumbprint in $pfxIdentity.thumbprints) {
            if (Test-Path -LiteralPath "Cert:\CurrentUser\My\$thumbprint") { throw 'PFX certificate already exists in the signing certificate store' }
        }
        # Register absent, validated thumbprints before import so partial imports
        # are also cleaned if Import-PfxCertificate fails midway through.
        $importedThumbprints = $pfxIdentity.thumbprints
        $certificates = @(Import-PfxCertificate -FilePath $pfx -Password $password -CertStoreLocation 'Cert:\CurrentUser\My')
        if (@($certificates | Where-Object { $_.Thumbprint -notin $importedThumbprints }).Count -ne 0) {
            throw 'PFX import returned an unexpected certificate'
        }
        $signingCertificates = @($certificates | Where-Object { $_.HasPrivateKey })
        if ($signingCertificates.Count -ne 1) { throw 'PFX must contain exactly one signing certificate with a private key' }
        $thumbprint = $signingCertificates[0].Thumbprint
        $fingerprints = @($signingCertificates[0].GetCertHashString([Security.Cryptography.HashAlgorithmName]::SHA256).ToLowerInvariant())
        Confirm-Fingerprint $fingerprints $expectedFingerprint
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
            Confirm-WindowsSignature $file $expectedFingerprint
        }
        # Python handles ZIP files without Compress-Archive's hidden-file omissions.
        Invoke-Checked 'python' @('tools/ci/release_tools.py', 'repack', '--staging', $Staging)
        Write-Receipt 'windows-msi' 'signtool verify /pa /all /v; RFC3161 SHA256 timestamp' $fingerprints
        Write-Receipt 'windows-portable' 'me.paxton.yanamix.exe: signtool verify /pa /all /v; RFC3161 SHA256 timestamp' $fingerprints
    }
} finally {
    try {
        $cleanupErrors = @()
        foreach ($thumbprint in $importedThumbprints) {
            try {
                if (Test-Path -LiteralPath "Cert:\CurrentUser\My\$thumbprint") {
                    Remove-Item -LiteralPath "Cert:\CurrentUser\My\$thumbprint" -DeleteKey -ErrorAction Stop
                }
            } catch { $cleanupErrors += $_ }
        }
        if ($cleanupErrors.Count -ne 0) { throw "Failed to clean $($cleanupErrors.Count) imported signing certificate(s)" }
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
