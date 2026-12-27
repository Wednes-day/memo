param(
    [string]$GradleHome = $env:GRADLE_HOME,
    [string]$DotNet
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/../..").Path
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }
$java = (Get-Command -Name $java -CommandType Application).Path
if (-not $DotNet) {
    $localSdk = Join-Path $root '.tools/dotnet/dotnet.exe'
    $DotNet = if (Test-Path -LiteralPath $localSdk) { $localSdk } else { 'dotnet' }
}
$DotNet = (Get-Command -Name $DotNet -CommandType Application).Path

if (-not $GradleHome) {
    $cache = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { Join-Path $HOME '.gradle' }
    $wrapper = Get-Content -LiteralPath "$root/android/gradle/wrapper/gradle-wrapper.properties" -Raw
    if ($wrapper -notmatch 'distributionUrl=.*?/(gradle-[\d.]+)-(bin|all)\.zip') {
        throw 'Could not find the Gradle version. Specify -GradleHome.'
    }
    $dist = $Matches[1]
    $folder = Join-Path $cache "wrapper/dists/$dist-$($Matches[2])"
    if (Test-Path -LiteralPath $folder) {
        $GradleHome = Get-ChildItem -LiteralPath $folder -Directory |
            ForEach-Object { Join-Path $_.FullName $dist } |
            Where-Object { Test-Path -LiteralPath "$_/lib" } |
            Select-Object -First 1
    }
}
if (-not $GradleHome) {
    throw 'No cached Gradle distribution. Run .\android\gradlew.bat --version or specify -GradleHome.'
}

$lib = Join-Path $GradleHome 'lib'
$stdlib = Get-ChildItem -LiteralPath $lib -File |
    Where-Object { $_.Name -match '^kotlin-stdlib-\d.*\.jar$' } |
    Select-Object -First 1 -ExpandProperty FullName
if (-not $stdlib) { throw 'Cannot locate the Kotlin standard library in the Gradle distribution.' }

$sdk = & $DotNet --version
if ($LASTEXITCODE -ne 0 -or $sdk -notmatch '^(\d+)\.' -or [int]$Matches[1] -lt 10) {
    throw 'Please install .NET SDK 10 or specify -DotNet.'
}
$classes = "$PSScriptRoot/obj/kotlin"
$wire = "$root/android/app/src/main/java/dev/memo/probe/ProbeWire.kt"
& $java -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath $stdlib -d $classes $wire "$PSScriptRoot/Interop.kt"
if ($LASTEXITCODE -ne 0) { throw 'Could not compile the Kotlin peer.' }
& $DotNet build "$PSScriptRoot/Interop.csproj" --nologo --configuration Release
if ($LASTEXITCODE -ne 0) { throw 'Could not compile the C# peer.' }
& $DotNet "$PSScriptRoot/bin/Release/net10.0/Interop.dll" $java "$classes;$stdlib"
if ($LASTEXITCODE -ne 0) { throw 'Protocol interop test failed.' }
