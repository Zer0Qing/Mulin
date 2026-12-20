# Compatibility entry point. Nine-module JVM unit lane only. No device discovery.
[CmdletBinding()]
param(
    [switch] $Fast,
    [switch] $RerunTasks,
    [switch] $NoReport,
    [switch] $SkipAndroidTest,
    [switch] $Gates,
    [switch] $Offline,
    [switch] $Plan,
    [string] $LogDir,
    [string] $Compare
)

$ErrorActionPreference = 'Stop'
if ($Fast) {
    Write-Warning 'Legacy -Fast forces --rerun-tasks. Use -RerunTasks explicitly or omit both to allow caching.'
}
Write-Host 'JVM unit tests (9 modules, previously 6). androidTest NOT-RUN. No device access.'
& (Join-Path $PSScriptRoot 'ci/run_ci_checks.ps1') -Lane unit -Source Worktree -Gates:$Gates `
    -RerunTasks:($RerunTasks -or $Fast) -NoReport:$NoReport -Offline:$Offline -Plan:$Plan `
    -LogDir $LogDir -Compare $Compare
exit $LASTEXITCODE
