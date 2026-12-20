[CmdletBinding()]
param(
    [string] $JavaBin,
    [string] $AndroidJar,
    [string] $BuildTools,
    [string] $ManifestPath,
    [string] $OutputApk
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

function Resolve-BuildPath {
    param([string] $Name, [string] $ExplicitPath, [string[]] $Candidates)

    if ($ExplicitPath) {
        return (Resolve-Path -LiteralPath $ExplicitPath).ProviderPath
    }
    foreach ($candidate in $Candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate)) {
            return (Resolve-Path -LiteralPath $candidate).ProviderPath
        }
    }
    throw "Supply -$Name with the path to the required tool or SDK component."
}

function Invoke-BuildTool {
    param([string] $Executable, [string[]] $Arguments)

    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Executable exited with code $LASTEXITCODE."
    }
}

function Get-BuildDependency {
    param([string] $Uri, [string] $Destination)

    if (Test-Path -LiteralPath $Destination -PathType Leaf) {
        return
    }
    $download = "$Destination.$([guid]::NewGuid()).download"
    try {
        Invoke-WebRequest -Uri $Uri -UseBasicParsing -OutFile $download
        try {
            [IO.File]::Move($download, $Destination)
        } catch [IO.IOException] {
            if (-not (Test-Path -LiteralPath $Destination -PathType Leaf)) {
                throw
            }
        }
    } finally {
        if (Test-Path -LiteralPath $download -PathType Leaf) {
            Remove-Item -LiteralPath $download
        }
    }
}

function Add-ApkEntry {
    param(
        [IO.Compression.ZipArchive] $Archive,
        [string] $Source,
        [string] $Entry
    )
    [void] [IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
        $Archive, $Source, $Entry, [IO.Compression.CompressionLevel]::Optimal
    )
}

$sdkRoots = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT) | Where-Object { $_ }
$javaCandidates = @()
if ($env:JAVA_HOME) {
    $javaCandidates += Join-Path $env:JAVA_HOME 'bin'
}

$platformCandidates = @($sdkRoots | ForEach-Object { Join-Path $_ 'platforms\android-35\android.jar' })
$buildToolsCandidates = @($sdkRoots | ForEach-Object { Join-Path $_ 'build-tools\35.0.0' })

$JavaBin = Resolve-BuildPath 'JavaBin' $JavaBin $javaCandidates
$AndroidJar = Resolve-BuildPath 'AndroidJar' $AndroidJar $platformCandidates
$BuildTools = Resolve-BuildPath 'BuildTools' $BuildTools $buildToolsCandidates

$java = Join-Path $JavaBin 'java.exe'
$keytool = Join-Path $JavaBin 'keytool.exe'
$aapt2 = Join-Path $BuildTools 'aapt2.exe'
$zipalign = Join-Path $BuildTools 'zipalign.exe'
$d8 = Join-Path $BuildTools 'lib\d8.jar'
$apksigner = Join-Path $BuildTools 'lib\apksigner.jar'
foreach ($requiredPath in @($java, $keytool, $aapt2, $zipalign, $d8, $apksigner, $AndroidJar)) {
    if (-not (Test-Path -LiteralPath $requiredPath -PathType Leaf)) {
        throw "Required file is missing: $requiredPath"
    }
}

$sourceRoot = Join-Path $PSScriptRoot 'app\src\main'
$manifest = if ($ManifestPath) {
    (Resolve-Path -LiteralPath $ManifestPath).ProviderPath
} else {
    Join-Path $sourceRoot 'AndroidManifest.xml'
}
$xposedResources = Join-Path $sourceRoot 'resources\META-INF\xposed'
$javaSources = @(Get-ChildItem -LiteralPath (Join-Path $sourceRoot 'java') -Filter '*.java' -File -Recurse)
if ($javaSources.Count -eq 0) {
    throw 'No Java source files were found.'
}
foreach ($metadata in @('java_init.list', 'module.prop', 'scope.list')) {
    if (-not (Test-Path -LiteralPath (Join-Path $xposedResources $metadata) -PathType Leaf)) {
        throw "Required LSPosed resource is missing: $metadata"
    }
}

[xml] $manifestXml = Get-Content -LiteralPath $manifest -Raw -Encoding UTF8
$usesSdk = $manifestXml.DocumentElement.SelectSingleNode('uses-sdk')
$minSdk = '1'
if ($null -ne $usesSdk) {
    $declaredMinSdk = $usesSdk.GetAttribute('minSdkVersion', 'http://schemas.android.com/apk/res/android')
    if ($declaredMinSdk) {
        $minSdk = $declaredMinSdk
    }
}
if ($minSdk -notmatch '^\d+$') {
    throw "Expected a numeric android:minSdkVersion in the manifest, got '$minSdk'."
}

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$cache = Join-Path $PSScriptRoot '.build'
$deps = Join-Path $cache 'deps'
$outputs = Join-Path $PSScriptRoot 'build\outputs'
New-Item -ItemType Directory -Path $deps, $outputs -Force | Out-Null
$apiAar = Join-Path $deps 'libxposed.aar'
$ecj = Join-Path $deps 'ecj.jar'
$maven = 'https://repo.maven.apache.org/maven2'
Get-BuildDependency "$maven/io/github/libxposed/api/102.0.0/api-102.0.0.aar" $apiAar
Get-BuildDependency "$maven/org/eclipse/jdt/ecj/3.38.0/ecj-3.38.0.jar" $ecj

$stage = Join-Path $cache ([guid]::NewGuid().ToString('N'))
$classesDir = Join-Path $stage 'classes'
$dexDir = Join-Path $stage 'dex'
New-Item -ItemType Directory -Path $classesDir, $dexDir | Out-Null
try {
    $apiJar = Join-Path $stage 'libxposed-api.jar'
    $apiArchive = [IO.Compression.ZipFile]::OpenRead($apiAar)
    try {
        $entry = $apiArchive.GetEntry('classes.jar')
        if ($null -eq $entry) {
            throw "Missing classes.jar in $apiAar"
        }
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $apiJar)
    } finally {
        $apiArchive.Dispose()
    }

    $compilerArguments = @(
        '-jar', $ecj, '-source', '8', '-target', '8', '-encoding', 'UTF-8',
        '-proc:none', '-classpath', "$AndroidJar;$apiJar",
        '-d', $classesDir
    ) + $javaSources.FullName
    Invoke-BuildTool $java $compilerArguments

    $compiledJar = Join-Path $stage 'compiled.jar'
    [IO.Compression.ZipFile]::CreateFromDirectory($classesDir, $compiledJar)
    Invoke-BuildTool $java @(
        '-cp', $d8, 'com.android.tools.r8.D8', '--release', '--min-api', $minSdk,
        '--lib', $AndroidJar, '--classpath', $apiJar, '--output', $dexDir, $compiledJar
    )

    $unsignedApk = Join-Path $stage 'unsigned.apk'
    Invoke-BuildTool $aapt2 @('link', '-I', $AndroidJar, '--manifest', $manifest, '-o', $unsignedApk)
    $archive = [IO.Compression.ZipFile]::Open($unsignedApk, [IO.Compression.ZipArchiveMode]::Update)
    try {
        foreach ($dex in Get-ChildItem -LiteralPath $dexDir -Filter 'classes*.dex' -File) {
            Add-ApkEntry $archive $dex.FullName $dex.Name
        }
        foreach ($resource in Get-ChildItem -LiteralPath $xposedResources -File) {
            Add-ApkEntry $archive $resource.FullName "META-INF/xposed/$($resource.Name)"
        }
    } finally {
        $archive.Dispose()
    }

    $keyStore = Join-Path $cache 'debug.keystore'
    if (-not (Test-Path -LiteralPath $keyStore -PathType Leaf)) {
        $newKeyStore = Join-Path $stage 'debug.keystore'
        Invoke-BuildTool $keytool @(
            '-genkeypair', '-keystore', $newKeyStore, '-storetype', 'PKCS12',
            '-storepass', 'android', '-keypass', 'android', '-alias', 'androiddebugkey',
            '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000',
            '-dname', 'CN=Android Debug,O=Android,C=US'
        )
        try {
            [IO.File]::Move($newKeyStore, $keyStore)
        } catch [IO.IOException] {
            if (-not (Test-Path -LiteralPath $keyStore -PathType Leaf)) {
                throw
            }
        }
    }

    $alignedApk = Join-Path $stage 'aligned.apk'
    $signedApk = Join-Path $stage 'signed.apk'
    Invoke-BuildTool $zipalign @('-f', '4', $unsignedApk, $alignedApk)
    Invoke-BuildTool $java @(
        '-jar', $apksigner, 'sign', '--ks', $keyStore, '--ks-key-alias', 'androiddebugkey',
        '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--out', $signedApk, $alignedApk
    )
    Invoke-BuildTool $java @('-jar', $apksigner, 'verify', $signedApk)
    if (!$OutputApk) {
        $OutputApk = Join-Path $outputs 'PineBoss.apk'
    }
    [IO.File]::Copy($signedApk, $outputApk, $true)
    Write-Output "APK: $outputApk"
} finally {
    $resolvedCache = (Resolve-Path -LiteralPath $cache).ProviderPath
    $resolvedStage = (Resolve-Path -LiteralPath $stage).ProviderPath
    if ([IO.Path]::GetDirectoryName($resolvedStage) -eq $resolvedCache) {
        Remove-Item -LiteralPath $resolvedStage -Recurse -Force
    }
}
