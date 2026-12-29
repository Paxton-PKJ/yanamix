# Inspect the generated MSI without installing or launching the application.
# Read the embedded cabinets and the installer's own directory table. Running
# msiexec /a can invoke installer actions and returned 1603 on the hosted image.
$ErrorActionPreference = 'Stop'
$packages = @(Get-ChildItem -LiteralPath 'app/desktop/build/compose/binaries/main/msi' -Filter '*.msi' -File)
if ($packages.Count -ne 1) { throw "Expected one generated MSI, found $($packages.Count)" }
$package = $packages[0]
$root = [IO.Path]::GetFullPath('build/ci-msi')
if (Test-Path -LiteralPath $root) { throw "Preserve existing MSI evidence: $root" }
New-Item -ItemType Directory -Path $root | Out-Null
$installer = New-Object -ComObject WindowsInstaller.Installer
$database = $installer.OpenDatabase($package.FullName, 0)
$properties = @{}
foreach ($name in @('ProductName', 'ProductVersion', 'ProductCode', 'Manufacturer')) {
    $view = $database.OpenView("SELECT ``Value`` FROM ``Property`` WHERE ``Property``='$name'")
    $view.Execute()
    $record = $view.Fetch()
    if ($null -eq $record) { throw "MSI missing $name" }
    $properties[$name] = $record.StringData(1)
    $view.Close()
}
$properties['platform'] = $database.SummaryInformation(0).Property(7)
$properties['source'] = $package.FullName
$signature = Get-AuthenticodeSignature -LiteralPath $package.FullName
if ($signature.Status -ne 'NotSigned') { throw "Expected unsigned MSI signing input, got $($signature.Status)" }
$properties['signatureStatus'] = 'unsigned'
$properties | ConvertTo-Json | Set-Content -LiteralPath "$root/properties.json" -Encoding utf8
$image = Join-Path $root 'image'
$cab = Join-Path $root 'payload'
# JDK 21 jpackage uses WiX 3 candle/light. Its companion dark tool reads the
# MSI without loading custom actions or requiring an administrative install.
$dark = Join-Path (Split-Path (Get-Command candle.exe -ErrorAction Stop).Source) 'dark.exe'
& $dark -nologo -x $cab -o (Join-Path $root 'package.wxs') $package.FullName
if ($LASTEXITCODE -ne 0) { throw "WiX cabinet extraction failed ($LASTEXITCODE)" }

function Get-TargetName([string]$value) {
    # MSI DefaultDir is target:source, and target may be short|long.
    $name = ($value.Split(':')[0]).Split('|')[-1]
    if (!$name -or $name -eq '..' -or $name -match '[/\\]') { throw "Unsafe MSI name: $value" }
    return $name
}

$directories = @{}
$view = $database.OpenView('SELECT `Directory`, `Directory_Parent`, `DefaultDir` FROM `Directory`')
$view.Execute()
while ($null -ne ($row = $view.Fetch())) {
    $directories[$row.StringData(1)] = @{ parent = $row.StringData(2); name = (Get-TargetName $row.StringData(3)) }
}
$view.Close()
$view = $database.OpenView('SELECT `File`.`File`, `File`.`FileName`, `File`.`FileSize`, `Component`.`Directory_` FROM `File`, `Component` WHERE `File`.`Component_` = `Component`.`Component`')
$view.Execute()
$count = 0
while ($null -ne ($row = $view.Fetch())) {
    $id = $row.StringData(1)
    if ($id -notmatch '^[a-zA-Z_][a-zA-Z0-9_.]*$') { throw "Invalid MSI file identifier: $id" }
    $source = Get-Item -LiteralPath (Join-Path $cab "File\$id")
    if ($source.Length -ne $row.IntegerData(3)) { throw "MSI size mismatch for $id" }
    $relative = Get-TargetName $row.StringData(2)
    $directory = $row.StringData(4)
    $seen = @{}
    while ($directory -and $directory -ne 'TARGETDIR') {
        if ($seen[$directory] -or !$directories.ContainsKey($directory)) { throw "Invalid MSI directory: $directory" }
        $seen[$directory] = $true
        $node = $directories[$directory]
        if ($node.name -ne '.') { $relative = Join-Path $node.name $relative }
        $directory = $node.parent
    }
    $destination = Join-Path $image $relative
    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($destination)) | Out-Null
    [IO.File]::Copy($source.FullName, $destination, $false)
    $count++
}
$view.Close()
if (!$count) { throw 'MSI did not contain files' }
Write-Output "Validated $count installed file sizes against the MSI database."
