param(
    [string]$OutDir = "",
    [switch]$IncludeDevelopmentDocs
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$versionMatch = Select-String -LiteralPath (Join-Path $repoRoot "build.gradle.kts") -Pattern 'val\s+pluginVersion\s*=\s*"([^"]+)"' | Select-Object -First 1
if (-not $versionMatch) { throw "无法读取插件版本" }
$version = $versionMatch.Matches[0].Groups[1].Value
if ([string]::IsNullOrWhiteSpace($OutDir)) { $OutDir = Join-Path $repoRoot "build/libs" }
New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
$zipPath = Join-Path $OutDir ("spw-ai-assistant-$version-source-" + (Get-Date -Format "yyyyMMdd-HHmmss-fff") + ".zip")

$excludeDirs = @('build', '.gradle', '.idea', '.git', '.kotlin', '.tmp', '.agents', 'target', 'out', 'logs', '__pycache__')
$excludeNames = @('config.json', 'presets.json', 'personal_preferences.json', 'chat_history.json', 'export_history.json', 'chatgpt_auth.json', 'bridge.json', 'bridge_settings.json', 'local.properties')
$excludeExts = @('.spmod', '.log', '.hprof', '.zip', '.pyc', '.exe', '.dll')
$files = [System.Collections.Generic.List[System.IO.FileInfo]]::new()
function Add-SourceFiles([string]$Directory) {
    foreach ($item in Get-ChildItem -LiteralPath $Directory -Force) {
        if ($item.PSIsContainer -and $excludeDirs -contains $item.Name) { continue }
        if (-not $item.PSIsContainer -and (($excludeNames -contains $item.Name) -or ($excludeExts -contains $item.Extension.ToLowerInvariant()))) { continue }
        $relative = $item.FullName.Substring($repoRoot.Length).TrimStart('\', '/').Replace('\', '/')
        if (-not $IncludeDevelopmentDocs -and -not $item.PSIsContainer -and
            ($relative -in @('AGENTS.md', 'ARCHITECTURE.md', 'CHANGELOG.md') -or $relative -match '^docs/[^/]+\.md$')) { continue }
        if ($item.Attributes -band [System.IO.FileAttributes]::ReparsePoint) { throw "源码包不接受联接或符号链接：$($item.Name)" }
        if ($item.PSIsContainer) { Add-SourceFiles $item.FullName } else { $files.Add($item) }
    }
}
Add-SourceFiles $repoRoot
$secretPattern = 'sk-[A-Za-z0-9]{20,}|AIza[A-Za-z0-9_-]{30,}'
foreach ($file in $files) {
    if ($file.Name -eq 'package-clean-source.ps1') { continue }
    $bytes = [System.IO.File]::ReadAllBytes($file.FullName)
    if ([regex]::IsMatch([System.Text.Encoding]::UTF8.GetString($bytes), $secretPattern)) {
        # 不把匹配内容写入日志。
        throw "检测到疑似凭据，已停止打包：$($file.Name)"
    }
}

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
# 原地创建唯一 ZIP，无复制目录、覆盖旧成品或删除步骤；失败时保留中间 ZIP 供检查。
$stream = [System.IO.File]::Open($zipPath, [System.IO.FileMode]::CreateNew)
try {
    $archive = [System.IO.Compression.ZipArchive]::new($stream, [System.IO.Compression.ZipArchiveMode]::Create, $true)
    try {
        foreach ($file in $files) {
            $relative = $file.FullName.Substring($repoRoot.Length).TrimStart('\', '/').Replace('\', '/')
            [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file.FullName, "spw-ai-assistant/$relative", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
        }
    } finally { $archive.Dispose() }
} finally { $stream.Dispose() }
Write-Host "Clean source archive created: $zipPath"
Write-Host "Version : $version"
Write-Host "Files   : $($files.Count)"
Write-Host "Secrets : 0"
