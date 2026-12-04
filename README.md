# Aura · SPW AI 音乐助手

[![Release](https://img.shields.io/github/v/release/Justmeowmeow/spw-ai-assistant?include_prereleases&style=flat-square)](https://github.com/Justmeowmeow/spw-ai-assistant/releases)
[![License](https://img.shields.io/github/license/Justmeowmeow/spw-ai-assistant?style=flat-square)](LICENSE)

**Aura** 是一款基于 [spw-workshop-api](https://github.com/Moriafly/spw-workshop-api) 开发的 Salt Player for Windows AI 音乐助手插件。v1.4.0 使用 Workshop API `0.1.0-dev25`、Compose Multiplatform `1.13.0`，针对当前 SPW `1.20.0` 发行包适配，离线兼容门禁已通过，实机交互待验收；具体宿主归档与验证范围见[发布验证记录](docs/RELEASE-VERIFICATION-1.4.0.md)。原生内嵌于 Salt Player 界面中，支持自定义 OpenAI 兼容 API 与多组预设管理、SSE 流式对话与 Markdown（含表格）渲染，结合本地曲库进行音乐品味分析与智能选歌，并支持一键将推荐歌单载入 SPW 当前播放队列开播。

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

SPW 功能的工具覆盖现状、待接入优先级与工作量评估见 [工具覆盖评估](docs/SPW-TOOL-COVERAGE-2026-12-04.md)。

## 开源协议

当前含在线元数据查询的组合版本按 [GPL-3.0-only](LICENSE) 分发；原 Aura 的 [Apache-2.0 许可](LICENSE-APACHE-2.0) 保留。改编来源、版权与修改说明见 [第三方声明](THIRD_PARTY_NOTICES.md)。分发本版本插件时请同时提供本版本的完整对应源码。

### 原生客户端与当前架构检查

Aura CLI/MCP 现以 Rust 原生程序交付，无需 Python 运行时；插件 UI、宿主桥和业务工具继续使用 Kotlin/JVM。接入与构建见 `cli/README.md`，本轮字体、UI、架构取舍及验证见 `docs/UI-ARCHITECTURE-RUST-2026-12-04.md`。发布先构建客户端，再执行 `gradlew test plugin -PrequireNativeCli=true`；GPL 对应源码与客户端 ZIP 随插件一并提供。
