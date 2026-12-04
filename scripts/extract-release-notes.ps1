param(
    [Parameter(Mandatory = $true)][string]$Tag,
    [string]$OutputPath = ".tmp/release-notes.md",
    [switch]$FromGitHub,
    [string]$Repository = $env:GITHUB_REPOSITORY
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$version = $Tag -replace '^v', ''
$versionMatch = Select-String -LiteralPath (Join-Path $repoRoot "build.gradle.kts") -Pattern 'val\s+pluginVersion\s*=\s*"([^"]+)"' | Select-Object -First 1
if (-not $versionMatch -or $versionMatch.Matches[0].Groups[1].Value -ne $version) {
    throw "发布标签与 pluginVersion 不一致：$Tag"
}
$changelogPath = Join-Path $repoRoot "CHANGELOG.md"
if (-not $FromGitHub -and (Test-Path -LiteralPath $changelogPath -PathType Leaf)) {
    $changelog = [System.IO.File]::ReadAllText($changelogPath)
    $pattern = '(?ms)^## \[' + [regex]::Escape($version) + '\][^\r\n]*\r?\n(?<body>.*?)(?=^## \[|\z)'
    $section = [regex]::Match($changelog, $pattern)
    if (-not $section.Success) { throw "本地 CHANGELOG.md 缺少发布说明：$Tag" }
    $body = $section.Groups['body'].Value
} else {
    if ([string]::IsNullOrWhiteSpace($Repository)) { $Repository = 'Justmeowmeow/spw-ai-assistant' }
    if ($Repository -notmatch '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$') { throw '无效的 GitHub 仓库名称' }
    $headers = @{Accept='application/vnd.github+json'; 'X-GitHub-Api-Version'='2022-11-28'; 'User-Agent'='Aura-release-notes'}
    if (-not [string]::IsNullOrWhiteSpace($env:GITHUB_TOKEN)) { $headers.Authorization = 'Bearer ' + $env:GITHUB_TOKEN }
    $release = $null
    # 列表接口可在令牌有权限时返回草稿；按标签读取的接口只保证返回已发布版本。
    for ($page = 1; $page -le 10; $page++) {
        $releases = Invoke-RestMethod -Uri "https://api.github.com/repos/$Repository/releases?per_page=100&page=$page" -Headers $headers -TimeoutSec 45
        $matchingReleases = @($releases | Where-Object tag_name -CEQ $Tag)
        if ($matchingReleases.Count -gt 1) { throw "同一标签存在多个 Release：$Tag" }
        if ($matchingReleases.Count -eq 1) { $release = $matchingReleases[0]; break }
        if (@($releases).Count -lt 100) { break }
    }
    if ($null -eq $release) {
        throw "未找到 $Tag 的 Release。请先在 GitHub 创建对应标签的草稿并填写更新日志，再推送标签；读取草稿需要有仓库权限的 GITHUB_TOKEN。"
    }
    $body = $release.body
}
if ([string]::IsNullOrWhiteSpace($body)) { throw "发布说明为空：$Tag" }
if (-not [System.IO.Path]::IsPathRooted($OutputPath)) { $OutputPath = Join-Path $repoRoot $OutputPath }
[System.IO.Directory]::CreateDirectory((Split-Path -Parent $OutputPath)) | Out-Null
[System.IO.File]::WriteAllText($OutputPath, $body.Trim() + "`n", [System.Text.UTF8Encoding]::new($false))
Write-Host "Release notes extracted for $Tag"
