param(
    [string]$JavaHome = $env:OLFACT_JAVA_HOME,
    [string]$KotlinHome = $env:OLFACT_KOTLIN_HOME,
    [string]$LibraryDir = $env:OLFACT_TEST_LIB_DIR,
    [switch]$ResolveDependencies
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..')).Path
$workspace = Split-Path $repo -Parent
if (!$JavaHome) { $JavaHome = Join-Path $workspace '.panelfm-tools/jdk21/jdk-21.0.13.1+2' }
if (!$KotlinHome) { $KotlinHome = Join-Path $workspace '.panelfm-tools/kotlin/kotlinc' }
if (!$LibraryDir) { $LibraryDir = Join-Path $workspace '.tools/olfact/lib' }
$java = Join-Path $JavaHome 'bin/java.exe'
$javac = Join-Path $JavaHome 'bin/javac.exe'
$compiler = Join-Path $KotlinHome 'lib/kotlin-compiler.jar'
$kotlinStdlib = Join-Path $KotlinHome 'lib/kotlin-stdlib.jar'
foreach ($required in @($java, $javac, $compiler, $kotlinStdlib)) {
    if (!(Test-Path $required)) { throw "Missing tool: $required. Set OLFACT_JAVA_HOME / OLFACT_KOTLIN_HOME." }
}
$catalog = Get-Content (Join-Path $repo 'gradle/libs.versions.toml') -Raw
function Version([string]$key) {
    $match = [regex]::Match($catalog, ('(?m)^' + [regex]::Escape($key) + '\s*=\s*"([^"]+)"'))
    if (!$match.Success) { throw "Missing version: $key" }
    return $match.Groups[1].Value
}
$media3 = Version 'media3'
$junit = Version 'junit'
$mediaDir = Join-Path (Split-Path $LibraryDir -Parent) 'media3'
$junitJar = Join-Path $LibraryDir "junit-$junit.jar"
$hamcrestJar = Join-Path $LibraryDir 'hamcrest-core-1.3.jar'
$mediaJars = @(
    (Join-Path $mediaDir "media3-common-$media3.jar"),
    (Join-Path $mediaDir "media3-datasource-$media3.jar"),
    # Versions required by media3-common 1.9.0 (see its POM/module metadata).
    (Join-Path $mediaDir 'guava-33.3.1-android.jar'),
    (Join-Path $mediaDir 'failureaccess-1.0.2.jar')
)
if ($ResolveDependencies) {
    $downloader = @'
import pathlib,sys,urllib.request,zipfile
lib=pathlib.Path(sys.argv[1]); media=pathlib.Path(sys.argv[2]); media3=sys.argv[3]; junit=sys.argv[4]
lib.mkdir(parents=True,exist_ok=True); media.mkdir(parents=True,exist_ok=True)
def fetch(url,target):
    if target.exists(): return
    with urllib.request.urlopen(url,timeout=30) as response:
        target.write_bytes(response.read())
    print('downloaded',target.name)
fetch(f'https://repo.maven.apache.org/maven2/junit/junit/{junit}/junit-{junit}.jar', lib/f'junit-{junit}.jar')
fetch('https://repo.maven.apache.org/maven2/org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar', lib/'hamcrest-core-1.3.jar')
for name in ['media3-common','media3-datasource']:
    target=media/f'{name}-{media3}.jar'
    if not target.exists():
        aar=media/f'{name}-{media3}.aar'
        fetch(f'https://dl.google.com/dl/android/maven2/androidx/media3/{name}/{media3}/{name}-{media3}.aar', aar)
        with zipfile.ZipFile(aar) as archive:
            target.write_bytes(archive.read('classes.jar'))
        print('extracted',target.name)
fetch('https://repo.maven.apache.org/maven2/com/google/guava/guava/33.3.1-android/guava-33.3.1-android.jar', media/'guava-33.3.1-android.jar')
fetch('https://repo.maven.apache.org/maven2/com/google/guava/failureaccess/1.0.2/failureaccess-1.0.2.jar', media/'failureaccess-1.0.2.jar')
'@
    & python -c $downloader $LibraryDir $mediaDir $media3 $junit
    if ($LASTEXITCODE -ne 0) { throw 'Dependency download failed.' }
}
$jars = @($junitJar, $hamcrestJar) + $mediaJars
foreach ($jar in $jars) {
    if (!(Test-Path $jar)) { throw "Missing dependency: $jar. Run with -ResolveDependencies once." }
}
$out = Join-Path $repo ('player/build/pure-jvm/secure-http/' + [guid]::NewGuid().ToString('N'))
$stubOut = Join-Path $out 'stubs'
$kotlinOut = Join-Path $out 'kotlin'
$testOut = Join-Path $out 'test'
$tmp = Join-Path $out 'tmp'
New-Item -ItemType Directory -Force -Path $stubOut, $kotlinOut, $testOut, $tmp | Out-Null
$optIn = Join-Path $out 'OptIn.kt'
Set-Content $optIn 'package androidx.annotation; import kotlin.reflect.KClass; annotation class OptIn(vararg val markerClass: KClass<*>)' -Encoding utf8
$stubSources = @(Get-ChildItem (Join-Path $PSScriptRoot 'stubs') -Filter '*.java' -Recurse | ForEach-Object FullName)
& $javac '-encoding' 'UTF-8' '-d' $stubOut @stubSources
if ($LASTEXITCODE -ne 0) { throw 'Android stub compilation failed.' }
$classpathSeparator = [IO.Path]::PathSeparator
$playerMain = Join-Path $repo 'player/src/main/java/cn/olfact/player'
$kotlinSources = @(
    (Join-Path $playerMain 'PlaybackRequestHeaders.kt'),
    (Join-Path $playerMain 'SecureHttpDataSource.kt'),
    $optIn
)
$kotlinClasspath = (@($kotlinStdlib, $stubOut) + $mediaJars) -join $classpathSeparator
& $java "-Djava.io.tmpdir=$tmp" '-cp' (Join-Path $KotlinHome 'lib/*') 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler' '-no-stdlib' '-no-reflect' '-jvm-target' '17' '-classpath' $kotlinClasspath '-d' $kotlinOut @kotlinSources
if ($LASTEXITCODE -ne 0) { throw 'Kotlin compilation failed.' }
$testClasspath = (@($kotlinOut, $stubOut, $kotlinStdlib) + $jars) -join $classpathSeparator
& $javac '-encoding' 'UTF-8' '-cp' $testClasspath '-d' $testOut (Join-Path $PSScriptRoot 'SecureHttpDataSourceTest.java')
if ($LASTEXITCODE -ne 0) { throw 'Java test compilation failed.' }
$runtimeClasspath = (@($testOut, $kotlinOut, $stubOut, $kotlinStdlib) + $jars) -join $classpathSeparator
& $java "-Djava.io.tmpdir=$tmp" '-cp' $runtimeClasspath 'org.junit.runner.JUnitCore' 'cn.olfact.player.SecureHttpDataSourceTest'
if ($LASTEXITCODE -ne 0) { throw 'SecureHttpDataSource JVM tests failed.' }
Write-Output 'Scope: real loopback HTTP, strict 206 checks and real Media3 datasource/common classes on the JVM; Android platform classes and playback are substituted. This is not an Android build, Media3 runtime or device test.'
