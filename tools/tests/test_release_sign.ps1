[CmdletBinding()]
param()

# Offline fixtures replace only external signing/store adapters in the parsed
# production script. No signing tool, real certificate, or certificate store is used.
$ErrorActionPreference = 'Stop'
$sourcePath = Join-Path $PSScriptRoot '../ci/release_sign.ps1'
$tokens = $null
$parseErrors = $null
$ast = [Management.Automation.Language.Parser]::ParseFile($sourcePath, [ref]$tokens, [ref]$parseErrors)
if ($parseErrors.Count) { throw ($parseErrors | Out-String) }
$source = $ast.Extent.Text
$fixtureNative = @'
function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    $script:Calls.Add(@{ program = $Program; arguments = $Arguments })
    if ($script:NativeFailure) { throw 'fixture native failure' }
    switch ([IO.Path]::GetFileName($Program)) {
        'zipalign.exe' {
            if ($Arguments[0] -ne '-c') { Copy-Item -LiteralPath $Arguments[-2] -Destination $Arguments[-1] }
        }
        'apksigner.bat' {
            if ($Arguments[0] -eq 'sign') {
                $keystoreIndex = [Array]::IndexOf($Arguments, '--ks') + 1
                $script:KeystorePayloads.Add([IO.File]::ReadAllText($Arguments[$keystoreIndex]))
                $outIndex = [Array]::IndexOf($Arguments, '--out') + 1
                Copy-Item -LiteralPath $Arguments[-1] -Destination $Arguments[$outIndex]
            } else {
                "Number of signers: $script:SignerCount"
                foreach ($fingerprint in $script:ReportedFingerprints) { "$script:SignerLabel certificate SHA-256 digest: $fingerprint" }
            }
        }
        'python' { Set-Content -LiteralPath (Join-Path $script:Staging 'windows-portable/signed.zip') -Value 'fixture ZIP' }
        'signtool.exe' {}
        default { throw "Unexpected fixture tool: $Program" }
    }
}
'@
$fixturePfx = @'
function Read-PfxIdentity([string]$File, [securestring]$Password) {
    return @{ fingerprint = $script:PfxFingerprint; thumbprints = @('fixture-leaf', 'fixture-chain') }
}
'@
$mockedSource = $source
$ast.FindAll({ param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -in @('Invoke-Checked', 'Read-PfxIdentity') }, $true) |
    Sort-Object { $_.Extent.StartOffset } -Descending | ForEach-Object {
        $replacement = if ($_.Name -eq 'Invoke-Checked') { $fixtureNative } else { $fixturePfx }
        $mockedSource = $mockedSource.Remove($_.Extent.StartOffset, $_.Extent.EndOffset - $_.Extent.StartOffset).Insert($_.Extent.StartOffset, $replacement)
    }
$fixtureScript = [scriptblock]::Create($mockedSource)

function Assert([bool]$Condition, [string]$Message) { if (!$Condition) { throw "Assertion failed: $Message" } }
function Expect-Failure([scriptblock]$Action, [string]$Message) {
    $failure = $null
    try { & $Action | Out-Null } catch { $failure = $_ }
    Assert ($null -ne $failure -and $failure.ToString().Contains($Message)) "Expected failure: $Message; got $failure"
}
function New-FixtureCertificate([string]$Fingerprint) {
    $certificate = [pscustomobject]@{ Thumbprint = 'fixture-leaf'; HasPrivateKey = $true; Fingerprint = $Fingerprint }
    $certificate | Add-Member -MemberType ScriptMethod -Name GetCertHashString -Value { param($Algorithm) return $this.Fingerprint }
    return $certificate
}
function Import-PfxCertificate {
    param($FilePath, $Password, $CertStoreLocation)
    $script:ImportCount++
    $script:Store['fixture-leaf'] = $true
    if ($script:ImportFailure) { throw 'fixture partial import failure' }
    $script:Store['fixture-chain'] = $true
    return (New-FixtureCertificate $script:PfxFingerprint), [pscustomobject]@{ Thumbprint = 'fixture-chain'; HasPrivateKey = $false }
}
function Get-AuthenticodeSignature {
    param($LiteralPath)
    return [pscustomobject]@{
        Status = $script:SignatureStatus
        SignerCertificate = New-FixtureCertificate $script:AuthenticodeFingerprint
        TimeStamperCertificate = if ($script:TimestampPresent) { [pscustomobject]@{} } else { $null }
    }
}
function Test-Path {
    param($LiteralPath)
    if ($LiteralPath.StartsWith('Cert:\')) { return $script:Store.ContainsKey(($LiteralPath -split '\\')[-1]) }
    return Microsoft.PowerShell.Management\Test-Path -LiteralPath $LiteralPath
}
function Remove-Item {
    param($LiteralPath, [switch]$DeleteKey, [switch]$Recurse, [switch]$Force, $ErrorAction)
    if ($LiteralPath.StartsWith('Cert:\')) {
        $thumbprint = ($LiteralPath -split '\\')[-1]
        $script:Removed.Add($thumbprint)
        if ($thumbprint -eq $script:CleanupFailure) { throw 'fixture certificate cleanup failure' }
        Assert $DeleteKey.IsPresent 'Imported private keys must be deleted'
        $script:Store.Remove($thumbprint)
    } else {
        $resolved = (Resolve-Path -LiteralPath $LiteralPath).Path
        $fixturePrefix = [IO.Path]::GetFullPath($fixtureRoot).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
        Assert ($resolved.StartsWith($fixturePrefix, [StringComparison]::OrdinalIgnoreCase)) 'Fixture cleanup stays within its own temporary directory'
        Microsoft.PowerShell.Management\Remove-Item -LiteralPath $LiteralPath -Recurse:$Recurse -Force:$Force -ErrorAction Stop
    }
}

$fixtureRoot = Join-Path ([IO.Path]::GetTempPath()) ('yanamix-sign-test-' + [guid]::NewGuid())
$environmentNames = @('RUNNER_TEMP', 'ANDROID_HOME', 'ProgramFiles(x86)',
    'ANDROID_KEYSTORE_BASE64', 'ANDROID_KEYSTORE_PASSWORD', 'ANDROID_KEY_ALIAS', 'ANDROID_KEY_PASSWORD', 'ANDROID_CERT_SHA256',
    'NIGHTLY_ANDROID_KEYSTORE_BASE64', 'NIGHTLY_ANDROID_KEYSTORE_PASSWORD', 'NIGHTLY_ANDROID_KEY_ALIAS', 'NIGHTLY_ANDROID_KEY_PASSWORD', 'NIGHTLY_ANDROID_CERT_SHA256',
    'WINDOWS_CERTIFICATE_BASE64', 'WINDOWS_CERTIFICATE_PASSWORD', 'WINDOWS_CERT_SHA256')
$previousEnvironment = @{}
foreach ($name in $environmentNames) { $previousEnvironment[$name] = [Environment]::GetEnvironmentVariable($name) }
$null = New-Item -ItemType Directory -Path $fixtureRoot
$script:ExpectedFingerprint = 'a' * 64
$script:OtherFingerprint = 'b' * 64
$caseNumber = 0
function Reset-Fixture {
    $script:caseNumber++
    $script:caseRoot = Join-Path $fixtureRoot $script:caseNumber
    $script:Staging = Join-Path $script:caseRoot 'staging'
    $env:RUNNER_TEMP = Join-Path $script:caseRoot 'secrets'
    $env:ANDROID_HOME = Join-Path $script:caseRoot 'sdk'
    ${env:ProgramFiles(x86)} = Join-Path $script:caseRoot 'program-files'
    $directories = @($env:RUNNER_TEMP, (Join-Path $env:ANDROID_HOME 'build-tools/36.0.0'),
        (Join-Path ${env:ProgramFiles(x86)} 'Windows Kits/10/bin/10.0.0.0/x64'))
    foreach ($target in @('android-mobile', 'android-tv', 'windows-msi', 'windows-portable/portable')) { $directories += Join-Path $script:Staging $target }
    $null = New-Item -ItemType Directory -Path $directories -Force
    foreach ($tool in @('zipalign.exe', 'apksigner.bat')) { Set-Content -LiteralPath (Join-Path $env:ANDROID_HOME "build-tools/36.0.0/$tool") -Value 'not executable' }
    Set-Content -LiteralPath (Join-Path ${env:ProgramFiles(x86)} 'Windows Kits/10/bin/10.0.0.0/x64/signtool.exe') -Value 'not executable'
    foreach ($target in @('android-mobile', 'android-tv')) { Set-Content -LiteralPath (Join-Path $script:Staging "$target/unsigned.apk") -Value 'synthetic APK' }
    Set-Content -LiteralPath (Join-Path $script:Staging 'windows-msi/unsigned.msi') -Value 'synthetic MSI'
    Set-Content -LiteralPath (Join-Path $script:Staging 'windows-portable/portable/me.paxton.yanamix.exe') -Value 'synthetic launcher'
    foreach ($prefix in @('ANDROID', 'NIGHTLY_ANDROID')) {
        [Environment]::SetEnvironmentVariable("${prefix}_KEYSTORE_BASE64", [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("synthetic-$prefix")))
        [Environment]::SetEnvironmentVariable("${prefix}_KEYSTORE_PASSWORD", 'fixture password')
        [Environment]::SetEnvironmentVariable("${prefix}_KEY_ALIAS", "fixture-$prefix")
        [Environment]::SetEnvironmentVariable("${prefix}_KEY_PASSWORD", 'fixture key password')
        [Environment]::SetEnvironmentVariable("${prefix}_CERT_SHA256", $script:ExpectedFingerprint)
    }
    $env:WINDOWS_CERTIFICATE_BASE64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes('synthetic PFX'))
    $env:WINDOWS_CERTIFICATE_PASSWORD = 'fixture password'
    $env:WINDOWS_CERT_SHA256 = $script:ExpectedFingerprint
    $script:Calls = [Collections.Generic.List[object]]::new()
    $script:KeystorePayloads = [Collections.Generic.List[string]]::new()
    $script:Removed = [Collections.Generic.List[string]]::new()
    $script:ReportedFingerprints = @($script:ExpectedFingerprint)
    $script:SignerCount = 1
    $script:SignerLabel = 'Signer #1'
    $script:PfxFingerprint = $script:ExpectedFingerprint
    $script:AuthenticodeFingerprint = $script:ExpectedFingerprint
    $script:Store = @{ 'unrelated-existing' = $true }
    $script:ImportCount = 0
    $script:ImportFailure = $false
    $script:NativeFailure = $false
    $script:CleanupFailure = ''
    $script:SignatureStatus = 'Valid'
    $script:TimestampPresent = $true
}
function Assert-SecretsCleaned { Assert (@(Get-ChildItem -LiteralPath $env:RUNNER_TEMP -Force).Count -eq 0) 'Ephemeral signing directory must be cleaned' }
function Assert-NoReceipt([string]$Target) { Assert (!(Test-Path -LiteralPath (Join-Path $script:Staging "$Target/signature-verified.json"))) 'Rejected signatures must not produce a receipt' }

try {
    foreach ($channel in @('official', 'nightly')) {
        Reset-Fixture
        if ($channel -eq 'nightly') {
            foreach ($target in @('windows-msi', 'windows-portable')) { Remove-Item -LiteralPath (Join-Path $script:Staging $target) -Recurse -Force }
            $env:ANDROID_CERT_SHA256 = 'invalid official fingerprint'
        }
        & $fixtureScript -Platform android -Staging $script:Staging -Channel $channel | Out-Null
        foreach ($target in @('android-mobile', 'android-tv')) {
            $receipt = Get-Content -LiteralPath (Join-Path $script:Staging "$target/signature-verified.json") -Raw | ConvertFrom-Json
            Assert ($receipt.certificate_sha256.Count -eq 1 -and $receipt.certificate_sha256[0] -eq $script:ExpectedFingerprint) 'APK receipt binds the expected certificate'
            Assert ($receipt.sha256 -eq (Get-FileHash -LiteralPath (Join-Path $script:Staging "$target/signed.apk") -Algorithm SHA256).Hash.ToLowerInvariant()) 'APK receipt binds file bytes'
        }
        $prefix = if ($channel -eq 'nightly') { 'NIGHTLY_ANDROID' } else { 'ANDROID' }
        $signCalls = @($script:Calls | Where-Object { $_.arguments[0] -eq 'sign' })
        Assert ($signCalls.Count -eq 2) 'Both Android targets must be signed'
        foreach ($call in $signCalls) {
            Assert ($call.arguments -contains "env:${prefix}_KEYSTORE_PASSWORD" -and $call.arguments -contains "env:${prefix}_KEY_PASSWORD") 'Only selected channel passwords reach apksigner'
            Assert ($call.arguments -contains "fixture-$prefix") 'Only selected channel alias reaches apksigner'
        }
        Assert ($script:KeystorePayloads.Count -eq 2 -and @($script:KeystorePayloads | Where-Object { $_ -cne "synthetic-$prefix" }).Count -eq 0) 'Only selected channel keystore bytes reach apksigner'
        Assert-SecretsCleaned
    }
    Reset-Fixture
    $env:ANDROID_CERT_SHA256 = $script:ExpectedFingerprint.ToUpperInvariant()
    $script:SignerLabel = 'V3.0 Signer:'
    & $fixtureScript -Platform android -Staging $script:Staging | Out-Null
    Assert-SecretsCleaned
    Reset-Fixture
    $script:SignerCount = 2
    Expect-Failure { & $fixtureScript -Platform android -Staging $script:Staging } 'one APK signer'
    Assert-NoReceipt 'android-mobile'
    Assert-SecretsCleaned
    Reset-Fixture
    $env:NIGHTLY_ANDROID_KEYSTORE_PASSWORD = ''
    Expect-Failure { & $fixtureScript -Platform android -Staging $script:Staging -Channel nightly } 'NIGHTLY_ANDROID_KEYSTORE_PASSWORD'
    Assert ($script:Calls.Count -eq 0) 'Missing Nightly key must not fall back to official signing'
    Assert-SecretsCleaned
    foreach ($fingerprint in @('', ('a' * 63), ('g' * 64), (('a' * 64) + "`n"), ('aa:' * 32))) {
        Reset-Fixture
        $env:ANDROID_CERT_SHA256 = $fingerprint
        Expect-Failure { & $fixtureScript -Platform android -Staging $script:Staging } '64 hexadecimal characters'
        Assert ($script:Calls.Count -eq 0) 'Malformed expected fingerprint must fail before tool invocation'
        Assert-SecretsCleaned
    }
    foreach ($reported in @(@(), @($script:OtherFingerprint), @($script:ExpectedFingerprint, $script:OtherFingerprint))) {
        Reset-Fixture
        $script:ReportedFingerprints = $reported
        Expect-Failure { & $fixtureScript -Platform android -Staging $script:Staging } 'does not match'
        Assert-NoReceipt 'android-mobile'
        Assert-SecretsCleaned
    }
    Reset-Fixture
    $script:NativeFailure = $true
    Expect-Failure { & $fixtureScript -Platform android -Staging $script:Staging } 'fixture native failure'
    Assert-SecretsCleaned
    Reset-Fixture
    Expect-Failure { & $fixtureScript -Platform windows -Staging $script:Staging -Channel nightly } 'only supports Android'
    Assert ($script:ImportCount -eq 0) 'Windows Nightly must not import any certificate'
    Reset-Fixture
    & $fixtureScript -Platform windows -Staging $script:Staging | Out-Null
    Assert ($script:Removed.Count -eq 2 -and $script:Store.Count -eq 1 -and $script:Store.ContainsKey('unrelated-existing')) 'Only imported certificates and keys are removed'
    foreach ($call in @($script:Calls | Where-Object { $_.arguments[0] -eq 'sign' })) {
        Assert ($call.arguments -contains '/tr' -and $call.arguments -contains 'https://timestamp.digicert.com' -and $call.arguments -contains '/td') 'Windows signing retains RFC3161 SHA256 timestamp arguments'
    }
    Assert-SecretsCleaned
    foreach ($failure in @('fingerprint', 'existing', 'partial-import', 'native', 'timestamp', 'status', 'authenticode', 'cleanup')) {
        Reset-Fixture
        switch ($failure) {
            'fingerprint' { $script:PfxFingerprint = $script:OtherFingerprint; $message = 'does not match' }
            'existing' { $script:Store['fixture-chain'] = $true; $message = 'already exists' }
            'partial-import' { $script:ImportFailure = $true; $message = 'partial import failure' }
            'native' { $script:NativeFailure = $true; $message = 'fixture native failure' }
            'timestamp' { $script:TimestampPresent = $false; $message = 'must have an RFC3161 timestamp' }
            'status' { $script:SignatureStatus = 'HashMismatch'; $message = 'signature is not valid' }
            'authenticode' { $script:AuthenticodeFingerprint = $script:OtherFingerprint; $message = 'does not match' }
            'cleanup' { $script:CleanupFailure = 'fixture-leaf'; $message = 'Failed to clean' }
        }
        Expect-Failure { & $fixtureScript -Platform windows -Staging $script:Staging } $message
        if ($failure -in @('fingerprint', 'existing')) { Assert ($script:ImportCount -eq 0 -and $script:Removed.Count -eq 0) 'Rejected PFX never changes the store' }
        if ($failure -eq 'partial-import') { Assert ($script:Removed.Count -eq 1 -and $script:Store.Count -eq 1) 'Partial imports still clean imported keys' }
        if ($failure -in @('native', 'timestamp', 'status', 'authenticode')) { Assert-NoReceipt 'windows-msi' }
        if ($failure -eq 'cleanup') { Assert ($script:Removed -contains 'fixture-chain') 'One cleanup error must not skip remaining imported certificates' }
        Assert ($script:Store.ContainsKey('unrelated-existing')) 'Unrelated pre-existing certificate stays untouched'
        Assert-SecretsCleaned
    }
    # Exercise the actual native exit-code adapter separately from fixture signing.
    $nativeDefinition = $ast.Find({ param($node) $node -is [Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'Invoke-Checked' }, $true)
    . ([scriptblock]::Create($nativeDefinition.Extent.Text))
    Expect-Failure { Invoke-Checked (Get-Process -Id $PID).Path @('-NoProfile', '-NonInteractive', '-Command', 'exit 9') } '(9)'
    Write-Output 'PASS: release signing offline fixtures; channel isolation, fingerprint checks, timestamp and cleanup failures'
} finally {
    foreach ($name in $environmentNames) { [Environment]::SetEnvironmentVariable($name, $previousEnvironment[$name]) }
    $resolvedFixtureRoot = (Resolve-Path -LiteralPath $fixtureRoot).Path
    Assert ($resolvedFixtureRoot -eq [IO.Path]::GetFullPath($fixtureRoot)) 'Fixture root resolves to its original temporary path'
    Microsoft.PowerShell.Management\Remove-Item -LiteralPath $resolvedFixtureRoot -Recurse -Force -ErrorAction Stop
}
