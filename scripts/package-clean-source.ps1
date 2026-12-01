param(
    [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$buildGradle = Join-Path $repoRoot "build.gradle.kts"

$versionMatch = Select-String -LiteralPath $buildGradle -Pattern 'val\s+pluginVersion\s*=\s*"([^"]+)"' | Select-Object -First 1
if (-not $versionMatch) {
    Write-Error "无法从 build.gradle.kts 读取 pluginVersion"
}
$version = $versionMatch.Matches[0].Groups[1].Value

if ([string]::IsNullOrWhiteSpace($OutDir)) {
    $OutDir = Split-Path -Parent $repoRoot
}
$zipPath = Join-Path $OutDir "spw-ai-assistant-v$version-github-clean.zip"

$excludeDirNames = @('build', '.gradle', '.idea', '.git', '.kotlin', 'out', 'logs')
$excludeFileNames = @('config.json', 'presets.json', 'chat_history.json', 'export_history.json', 'chatgpt_auth.json', 'local.properties')
$excludeExts = @('.spmod', '.log', '.hprof', '.zip')

$files = Get-ChildItem -LiteralPath $repoRoot -Recurse -File | Where-Object {
    $rel = $_.FullName.Substring($repoRoot.Length).TrimStart('\', '/')
    $parts = $rel -split '[\\/]'
    if ($parts.Length -gt 1) {
        foreach ($p in $parts[0..($parts.Length - 2)]) {
            if ($excludeDirNames -contains $p) { return $false }
        }
    }
    if ($excludeFileNames -contains $_.Name) { return $false }
    if ($excludeExts -contains $_.Extension.ToLowerInvariant()) { return $false }
    return $true
}

$stageRoot = Join-Path $env:TEMP ("spw-clean-" + [guid]::NewGuid().ToString("N"))
$stageProj = Join-Path $stageRoot "spw-ai-assistant"
New-Item -ItemType Directory -Path $stageProj -Force | Out-Null

try {
    foreach ($f in $files) {
        $rel = $f.FullName.Substring($repoRoot.Length).TrimStart('\', '/')
        $dest = Join-Path $stageProj $rel
        $destDir = Split-Path -Parent $dest
        if (-not (Test-Path -LiteralPath $destDir)) {
            New-Item -ItemType Directory -Path $destDir -Force | Out-Null
        }
        Copy-Item -LiteralPath $f.FullName -Destination $dest -Force
    }

    # 敏感信息扫描（排除本脚本自身正则表达式）
    $secretHits = Get-ChildItem -LiteralPath $stageProj -Recurse -File |
        Where-Object { $_.Name -ne "package-clean-source.ps1" } |
        Select-String -Pattern 'sk-[A-Za-z0-9]{20,}|AIza[A-Za-z0-9_-]{30,}'
    if ($secretHits) {
        Write-Error "检测到疑似 API Key 泄露，已中止打包：`n$($secretHits | Out-String)"
    }

    if (Test-Path -LiteralPath $zipPath) {
        Remove-Item -LiteralPath $zipPath -Force
    }

    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::CreateFromDirectory(
        $stageRoot,
        $zipPath,
        [System.IO.Compression.CompressionLevel]::Optimal,
        $false
    )

    Write-Host "Clean source archive created: $zipPath"
    Write-Host "Version : $version"
    Write-Host "Files   : $($files.Count)"
    Write-Host "Secrets : 0"
} finally {
    if (Test-Path -LiteralPath $stageRoot) {
        Remove-Item -LiteralPath $stageRoot -Recurse -Force
    }
}
