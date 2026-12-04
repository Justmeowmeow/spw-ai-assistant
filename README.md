# Aura · SPW AI 音乐助手

[![Release](https://img.shields.io/github/v/release/Justmeowmeow/spw-ai-assistant?include_prereleases&style=flat-square)](https://github.com/Justmeowmeow/spw-ai-assistant/releases)
[![License](https://img.shields.io/github/license/Justmeowmeow/spw-ai-assistant?style=flat-square)](LICENSE)

**Aura** 是融入 Salt Player for Windows 的 AI 音乐助理，让你用自然语言探索音乐、控制播放和管理本地曲库。它把音乐推荐、歌单整理、标签与封面编辑、文件管理和定时操作带入对话，也能通过 CLI / MCP 与外部 AI 助手协作。

v1.4.0 面向 SPW `1.20.0` 适配，已通过离线兼容检查，实机交互待验收。

## 功能特性

- **融入播放器**：原生内嵌界面，跟随浅色、深色主题，可选择侧栏或顶部入口。
- **自由选择模型**：支持 DeepSeek、OpenAI、Claude、Gemini 等服务、自定义 API 和本地 Ollama；可使用 ChatGPT 登录，并保存、切换多组预设。
- **流畅的聊天体验**：流式回复、思考强度切换、快捷指令、多会话历史，支持编辑重发、重新生成与 Markdown 排版。
- **发现好音乐**：结合本地曲库、当前播放、歌词和听歌记录分析品味、推荐歌曲；推荐歌单可直接播放、加入队列或保存。
- **用对话控制播放**：播放、暂停、切歌、调节音量与倍速，管理队列、原生歌单、收藏和曲库文件夹。
- **整理音乐资料**：批量编辑文件标签，查询在线元数据，预览并更换封面，导入、合并和去重歌单。
- **检查与整理曲库**：查找失效条目和重复候选，按需移动、重命名文件，移出曲库或送入系统回收站。
- **安排定时操作**：例如「半小时后暂停」或「十分钟后调低音量」，支持查询、取消和替换任务；退出播放器会取消等待中的任务。
- **连接外部 AI 助手**：通过 Windows 原生 CLI 和 MCP 接入其他智能体，安装与使用见 [接入指南](cli/README.md)。

标签、封面和文件整理等操作会先展示预览，确认后执行。具体用法与限制可在插件顶部的「用户手册」中查看，插件设置中也可检查更新。

## 快速上手

1. 前往 [Releases](https://github.com/Justmeowmeow/spw-ai-assistant/releases) 下载最新的 `.spmod` 插件包，在 Salt Player for Windows 的「设置 → 模组管理」中本地导入并启用。
2. 授权插件所需的 `library-read` 与 `class-transform` 权限。
3. 在「设置 → 模组管理 → Aura」中点击 **「模型与预设管理」**：
   - 选择 **服务商预设**（如 DeepSeek、OpenAI、ChatGPT 订阅（OAuth）或本地 Ollama）；
   - 填写 **API Key**（ChatGPT 订阅可直接点击「使用 ChatGPT 登录」，本地 Ollama 可留空）；
   - 点击 **模型** 下拉栏自动拉取并点选可用模型，点击 **测试连接** 验证后 **保存并启用** 即可使用。

## 所需权限与隐私说明

- `library-read`：只读访问本地曲库元数据与当前播放歌曲信息，不修改本地音频文件或曲库数据库。
- `class-transform`：用于在 Salt Player 原生界面中嵌入左侧栏 / 顶部标题栏入口与主对话页面，并联动路由切换与播放队列载入。
- **隐私与密钥安全**：插件不内置任何第三方中转服务器，仅在你主动提问时将必要的曲库统计或检索结果发送至你配置的 API 地址；API Key、多组预设与对话历史仅保存在本机用户目录（`~/.spw-ai-assistant/` 与 SPW 插件数据目录）中，请勿将本地配置文件公开分享。

## 开源协议

当前含在线元数据查询的组合版本按 [GPL-3.0-only](LICENSE) 分发；原 Aura 的 [Apache-2.0 许可](LICENSE-APACHE-2.0) 保留。改编来源、版权与修改说明见 [第三方声明](THIRD_PARTY_NOTICES.md)。分发本版本插件时请同时提供本版本的完整对应源码。

## CLI / MCP 接入

Windows 原生客户端无需安装 Python，接入方式见 [CLI / MCP 使用说明](cli/README.md)。

<details>
<summary>从源码构建</summary>

构建环境：JDK 25、Rust 1.100.1（Windows x64 GNU）。使用仓库自带的 Gradle Wrapper，依赖由 Gradle 与 Cargo 下载。

```powershell
cargo build --manifest-path cli/Cargo.toml --release --locked
.\gradlew.bat test plugin -PrequireNativeCli=true --no-daemon
```

插件输出到 `build/libs/`，原生客户端输出到 `cli/target/release/aura.exe`。修改宿主桥接或界面后，还需对实际 SPW 归档运行 `scripts/verify-abi.ps1 -RequireHost -SpwHostArchive <宿主归档路径>`；公开 CI 不包含商业宿主归档。

更新日志在 [GitHub Releases](https://github.com/Justmeowmeow/spw-ai-assistant/releases) 维护。发布新版本时先创建与版本标签对应的 Release 草稿并填写正文，再推送标签；发布流程会读取该正文，缺失时停止发布。

</details>
