<#
.SYNOPSIS
Run affected working-tree checks. Use -Plan to preview the actual command selection.
.DESCRIPTION
-Lane lanes follows changes in Worktree mode. Add -Full for every lane script.
-Lane all runs all five groups. -Source Commit requires a clean checkout.
-ExpectTest 'module=class#method' requires fresh XML and does not filter tests.
See ci/README.md for details.
#>
[CmdletBinding()]
param(
    [ValidateSet('affected', 'all', 'workflow', 'ci-scripts', 'lanes', 'static', 'unit', 'debug')]
    [string] $Lane = 'affected',
    [string] $ChangedScopes = '',
    [ValidateSet('Commit', 'Worktree')]
    [string] $Source = 'Worktree',
    [string] $WorktreeBase = 'HEAD',
    [string] $LogDir,
    [string] $Compare,
    [string[]] $ExpectTest,
    [switch] $Full,
    [switch] $Plan,
    [switch] $Offline,
    [switch] $RerunTasks,
    [switch] $NoReport,
    [switch] $Gates
)

$ErrorActionPreference = 'Stop'
if ($PSBoundParameters.ContainsKey('ChangedScopes') -and -not $PSBoundParameters.ContainsKey('Source')) {
    $Source = 'Commit'
}
if ($Source -ne 'Worktree' -and $PSBoundParameters.ContainsKey('WorktreeBase')) {
    throw '-WorktreeBase requires -Source Worktree.'
}
$python = if (Get-Command python3 -ErrorAction SilentlyContinue) { 'python3' } else { 'python' }
$arguments = @('-X', 'utf8', '-B', (Join-Path $PSScriptRoot 'script/run_ci_checks.py'),
    '--lane', $Lane.ToLowerInvariant(), '--source', $Source.ToLowerInvariant(),
    "--worktree-base=$WorktreeBase", "--changed-scopes=$ChangedScopes")
if ($LogDir) { $arguments += @('--log-dir', $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($LogDir)) }
if ($Compare) { $arguments += @('--compare', (Resolve-Path -LiteralPath $Compare).Path) }
foreach ($target in $ExpectTest) { $arguments += @('--expect-test', $target) }
if ($Full) { $arguments += '--full' }
if ($Plan) { $arguments += '--plan' }
if ($Offline) { $arguments += '--offline' }
if ($RerunTasks) { $arguments += '--rerun-tasks' }
if ($NoReport) { $arguments += '--no-report' }
if ($Gates) { $arguments += '--gates' }
& $python @arguments
exit $LASTEXITCODE
