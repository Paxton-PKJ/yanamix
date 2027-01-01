param(
    [Parameter(Mandatory = $true)][string]$JavaHome,
    [Parameter(Mandatory = $true)][string]$OutputDirectory
)
$ErrorActionPreference = 'Stop'
$vswhere = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer\vswhere.exe'
if (-not (Test-Path -LiteralPath $vswhere)) { throw 'MSVC x64 C++ build tools and vswhere are required to build the Windows atlas bridge.' }
$installation = & $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if ($LASTEXITCODE -ne 0 -or -not $installation) { throw 'No installed MSVC x64 C++ toolchain was found.' }
$toolset = Get-ChildItem -LiteralPath (Join-Path $installation 'VC\Tools\MSVC') -Directory |
    Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin\Hostx64\x64\cl.exe') } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (-not $toolset) { throw 'The MSVC installation has no x64 compiler.' }
$sdk = (Get-ItemProperty -LiteralPath 'HKLM:\SOFTWARE\Microsoft\Windows Kits\Installed Roots').KitsRoot10
$sdkVersion = Get-ChildItem -LiteralPath (Join-Path $sdk 'Include') -Directory |
    Where-Object { (Test-Path -LiteralPath (Join-Path $_.FullName 'um\Windows.h')) -and (Test-Path -LiteralPath (Join-Path $_.FullName 'ucrt\stdio.h')) } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if (-not $sdkVersion) { throw 'A complete Windows SDK (UM, Shared, UCRT headers/libraries) is required.' }
$compiler = Join-Path $toolset.FullName 'bin\Hostx64\x64\cl.exe'
$includes = @((Join-Path $PSScriptRoot 'skia'), (Join-Path $JavaHome 'include'), (Join-Path $JavaHome 'include\win32'), (Join-Path $toolset.FullName 'include'))
foreach ($part in @('ucrt', 'shared', 'um', 'winrt')) { $includes += Join-Path $sdkVersion.FullName $part }
$libraries = @((Join-Path $toolset.FullName 'lib\x64'), (Join-Path $sdk "Lib\$($sdkVersion.Name)\ucrt\x64"), (Join-Path $sdk "Lib\$($sdkVersion.Name)\um\x64"))
foreach ($directory in ($includes + $libraries)) { if (-not (Test-Path -LiteralPath $directory)) { throw "Missing native toolchain input: $directory" } }
if (-not (Test-Path -LiteralPath (Join-Path $JavaHome 'include\jni.h'))) { throw 'Windows Java JNI headers were not found.' }
$inputs = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'skia\upstream.json') -Raw | ConvertFrom-Json
foreach ($inputFile in $inputs.files) {
    $actual = (Get-FileHash -LiteralPath (Join-Path $PSScriptRoot "skia\$($inputFile.path)") -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne $inputFile.sha256) { throw "Pinned Skia input SHA mismatch: $($inputFile.path)" }
}
New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$arguments = @('/nologo', '/std:c++17', '/EHsc', '/MT', '/O2', '/DNDEBUG', '/DSK_RELEASE', '/LD',
    (Join-Path $PSScriptRoot 'ParagraphRuns.cpp'), "/Fo$OutputDirectory\ParagraphRuns.obj", "/Fe$OutputDirectory\yanamix-danmaku-atlas.dll")
foreach ($directory in $includes) { $arguments += "/I$directory" }
# Nightly reviews the embedded bridge by SHA-256. A wall-clock COFF stamp would
# invalidate the reviewed inventory on every clean build of identical sources.
$arguments += @('/link', '/Brepro')
foreach ($directory in $libraries) { $arguments += "/LIBPATH:$directory" }
$arguments += 'kernel32.lib'
$env:PATH = "$(Split-Path -Parent $compiler);$env:PATH"
$ErrorActionPreference = 'Continue'
& $compiler @arguments
$nativeExit = $LASTEXITCODE
$ErrorActionPreference = 'Stop'
Write-Output "ATLAS_NATIVE_EXIT=$nativeExit"
exit $nativeExit
