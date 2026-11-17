param(
    [ValidateSet('assembleRelease', 'lintRelease', 'tasks')]
    [string]$Task = 'assembleRelease',
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$builder = Join-Path $PSScriptRoot 'run-android-build.py'
$builderArguments = @('-B', $builder, '--task', $Task)
if ($Offline) { $builderArguments += '--offline' }
& python @builderArguments
exit $LASTEXITCODE
