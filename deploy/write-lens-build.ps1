# Run after process-resources and before packaging the application.
[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Version,
    [string]$Project = ".",
    [string]$Classes = "target/classes",
    [string]$BuildNumber = $env:BUILD_NUMBER
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath $Project).Path
$commit = git -C $root rev-parse --verify HEAD
if ($LASTEXITCODE -ne 0 -or $commit -notmatch '^[0-9a-f]{40,64}$') { throw 'Missing Git commit' }
$branch = git -C $root branch --show-current
if ($LASTEXITCODE -ne 0) { throw 'Cannot identify Git branch' }
$changes = git -C $root status --porcelain --untracked-files=normal
if ($LASTEXITCODE -ne 0) { throw 'Cannot identify workspace state' }
$dirty = ([bool]$changes).ToString().ToLowerInvariant()
if ($Version -notmatch '^[A-Za-z0-9._+-]{1,100}$') { throw 'Invalid version' }
if ($BuildNumber -and $BuildNumber -notmatch '^[A-Za-z0-9_.-]{1,40}$') { throw 'Invalid build number' }
if (![IO.Path]::IsPathRooted($Classes)) { $Classes = Join-Path $root $Classes }
$meta = Join-Path $Classes 'META-INF'
New-Item -ItemType Directory -Force -Path $meta | Out-Null
$properties = @(
    "version=$Version"
    "gitCommit=$commit"
    "branch=$branch"
    "dirty=$dirty"
    "buildNumber=$BuildNumber"
    "builtAt=$([DateTime]::UtcNow.ToString('o'))"
)
[IO.File]::WriteAllLines((Join-Path $meta 'lens-build.properties'), $properties, [Text.UTF8Encoding]::new($false))
