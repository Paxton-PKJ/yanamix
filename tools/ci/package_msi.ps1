# Inspect the generated MSI without installing or launching the application.
# Administrative extraction checks MSI contents, rather than a separate app image.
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
$image = "$root/image"
$log = "$root/extract.log"
$process = Start-Process -FilePath msiexec.exe -ArgumentList @('/a', "`"$($package.FullName)`"", '/qn', "TARGETDIR=`"$image`"", '/l*v', "`"$log`"") -WindowStyle Hidden -PassThru -Wait
"MSI_ADMIN_EXIT=$($process.ExitCode)"
if ($process.ExitCode -ne 0) { throw "MSI administrative extraction failed; see $log" }
