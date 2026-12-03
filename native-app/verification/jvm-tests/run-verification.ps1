param(
    [ValidateSet('domainTest', 'domainRegressionTest', 'sqliteTest', 'nativeEnvironmentCheck', 'legacyOwnerTest', 'nativeUiTest', 'moduleTest', 'preview3NativeTest', 'nativeRegression', 'test', 'classes', 'testClasses', 'prepareVerificationDependencies')]
    [string]$Task = 'domainTest',
    [string]$TestFilter,
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
if ($TestFilter -and $Task -in @('nativeRegression', 'classes', 'testClasses', 'prepareVerificationDependencies')) {
    throw 'TestFilter requires a single Gradle Test task.'
}
$workspace = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
$portable = Join-Path $workspace 'tools-portable'
$javaHome = Join-Path $portable 'jdk\jdk-17.0.20.1+1'
$gradle = Join-Path $portable 'gradle\gradle-8.9\bin\gradle.bat'
$gradleCache = Join-Path $portable 'jvm-verification-cache'
$processHome = Join-Path $gradleCache 'home'
$processTemp = Join-Path $gradleCache 'tmp'
$nativeTestTemp = $null
if ($Task -in @('sqliteTest', 'nativeEnvironmentCheck', 'legacyOwnerTest', 'nativeUiTest', 'moduleTest', 'preview3NativeTest', 'nativeRegression', 'test')) {
    # Native Windows SQLite cannot open the long class/method paths under this workspace.
    # Keep the original tests and NATIVE SQLite, using a short, task-owned test-only root.
    $digest = [Security.Cryptography.SHA256]::Create()
    try {
        $workspaceBytes = [Text.Encoding]::UTF8.GetBytes($workspace.ToUpperInvariant())
        $suffix = [BitConverter]::ToString($digest.ComputeHash($workspaceBytes), 0, 5).Replace('-', '')
    } finally {
        $digest.Dispose()
    }
    $nativeTestTemp = Join-Path ([IO.Path]::GetTempPath()) "h4-$suffix"
    $ownerMarker = Join-Path $nativeTestTemp '.haoduoyu-verification-owner'
    $ownerText = "haoduoyu-native-jvm-verification`n$workspace"
    if (Test-Path -LiteralPath $nativeTestTemp) {
        if (-not (Test-Path -LiteralPath $ownerMarker -PathType Leaf) -or
                [IO.File]::ReadAllText($ownerMarker) -ne $ownerText) {
            throw "Short native temp directory is not owned by this workspace: $nativeTestTemp"
        }
    } else {
        New-Item -ItemType Directory -Path $nativeTestTemp | Out-Null
        [IO.File]::WriteAllText($ownerMarker, $ownerText, [Text.UTF8Encoding]::new($false))
    }
}

if (-not (Test-Path -LiteralPath (Join-Path $javaHome 'bin\javac.exe'))) {
    throw "Portable JDK compiler is missing: $javaHome"
}
if (-not (Test-Path -LiteralPath $gradle)) { throw "Portable Gradle is missing: $gradle" }
foreach ($path in @($gradleCache, $processHome, $processTemp)) {
    New-Item -ItemType Directory -Path $path -Force | Out-Null
}

$previousJavaHome = $env:JAVA_HOME
$previousGradleHome = $env:GRADLE_USER_HOME
$previousGradleOpts = $env:GRADLE_OPTS
$previousTemp = $env:TEMP
$previousTmp = $env:TMP
try {
    $env:JAVA_HOME = $javaHome
    $env:GRADLE_USER_HOME = $gradleCache
    $env:GRADLE_OPTS = "-Duser.home=$processHome -Djava.io.tmpdir=$processTemp"
    $env:TEMP = $processTemp
    $env:TMP = $processTemp
    $jvmOptions = "-Xmx1536m -Duser.home=$processHome -Djava.io.tmpdir=$processTemp -Dfile.encoding=UTF-8"
    $arguments = @('--no-daemon', '--console=plain', '--max-workers=2', '--no-watch-fs', '--project-dir', $PSScriptRoot,
        '--gradle-user-home', $gradleCache, "-Dorg.gradle.jvmargs=$jvmOptions", $Task)
    if ($nativeTestTemp) { $arguments += "-PverificationTempDir=$nativeTestTemp" }
    if ($TestFilter) { $arguments += @('--tests', $TestFilter) }
    if ($Offline) { $arguments += '--offline' }
    & $gradle @arguments
    if ($LASTEXITCODE -ne 0) { throw "Gradle $Task failed with exit code $LASTEXITCODE" }
} finally {
    $env:JAVA_HOME = $previousJavaHome
    $env:GRADLE_USER_HOME = $previousGradleHome
    $env:GRADLE_OPTS = $previousGradleOpts
    $env:TEMP = $previousTemp
    $env:TMP = $previousTmp
}
