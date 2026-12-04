param(
    [Parameter(Mandatory = $true)][string]$Tag,
    [string]$OutputPath = ".tmp/release-notes.md"
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$version = $Tag -replace '^v', ''
$versionMatch = Select-String -LiteralPath (Join-Path $repoRoot "build.gradle.kts") -Pattern 'val\s+pluginVersion\s*=\s*"([^"]+)"' | Select-Object -First 1
if (-not $versionMatch -or $versionMatch.Matches[0].Groups[1].Value -ne $version) {
    throw "发布标签与 pluginVersion 不一致：$Tag"
}
$changelog = [System.IO.File]::ReadAllText((Join-Path $repoRoot "CHANGELOG.md"))
$pattern = '(?ms)^## \[' + [regex]::Escape($version) + '\][^\r\n]*\r?\n(?<body>.*?)(?=^## \[|\z)'
$section = [regex]::Match($changelog, $pattern)
if (-not $section.Success -or [string]::IsNullOrWhiteSpace($section.Groups['body'].Value)) {
    throw "CHANGELOG.md 缺少发布说明：$Tag"
}
if (-not [System.IO.Path]::IsPathRooted($OutputPath)) { $OutputPath = Join-Path $repoRoot $OutputPath }
[System.IO.Directory]::CreateDirectory((Split-Path -Parent $OutputPath)) | Out-Null
[System.IO.File]::WriteAllText($OutputPath, $section.Groups['body'].Value.Trim() + "`n", [System.Text.UTF8Encoding]::new($false))
Write-Host "Release notes extracted for $Tag"
