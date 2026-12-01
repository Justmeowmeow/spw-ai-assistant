# Aura · SPW AI 音乐助手

[![Release](https://img.shields.io/github/v/release/Justmeowmeow/spw-ai-assistant?include_prereleases&style=flat-square)](https://github.com/Justmeowmeow/spw-ai-assistant/releases)
[![License](https://img.shields.io/github/license/Justmeowmeow/spw-ai-assistant?style=flat-square)](LICENSE)
![Kotlin](https://img.shields.io/badge/Kotlin-Compose%20Multiplatform-7F52FF?style=flat-square)
![Platform](https://img.shields.io/badge/Platform-Windows%20%7C%20SPW-0078D4?style=flat-square)

适用于 Salt Player for Windows（SPW）的 AI 音乐助手插件。支持配置多种在线大模型或本地 Ollama 模型，结合本地曲库与当前播放状态进行对话、品味分析与智能选歌，并可将推荐歌单一键载入 SPW 播放队列开播。

> 非官方社区插件。在线 AI 能力依赖你自行配置的模型服务接口，使用前需在插件设置中填写 API Key 或连接本地模型。

## 主要功能

- **入口随心切换**：支持在设置中实时切换**左侧栏入口**或**顶部标题栏图标**，无需重启即可生效。
- **多厂商预设与模型拉取**：内置主流服务商与本地 Ollama 预设，支持保存多套配置并随时切换；点击模型下拉栏自动拉取当前接口可用模型列表，支持一键测试连接与未保存修改提醒。
- **流式对话与排版**：支持实时流式输出与随时中断，支持列表、代码块、表格等排版显示与一键复制 AI 回复。
- **本地曲库感知**：可读取本地曲库与当前播放曲目信息，基于真实曲库数据进行听歌品味分析、歌曲解读与场景选歌，避免编造不存在的歌曲。
- **推荐歌单与播放联动**：AI 选歌完成后会在对话中生成持久化歌单卡片（重启 SPW 仍保留），可展开浏览全部曲目或点播单曲；点击「立即播放」后再替换 SPW 当前播放队列并起播，不打断选歌过程中的正常听歌。

## 界面预览

![Aura 欢迎页](docs/images/preview-home.png)
*欢迎页主视图：快捷推荐卡片、历史会话与新对话入口、底部模型与思考强度切换*

![Aura 对话选歌与推荐歌单](docs/images/preview-playlist.png)
*智能选歌视图：思考过程折叠展示、推荐歌单卡片（立即播放 / 追加队列 / 存为 SPW 歌单）*

<details>
<summary>更多界面截图（快捷指令、提示词排队、模型与预设管理）</summary>

![Aura 快捷指令面板](docs/images/preview-slash.png)
*快捷指令面板：输入 `/` 一键呼出常用音乐助手指令，支持键盘上下选择与过滤*

![Aura 提示词排队](docs/images/preview-queue.png)
*提示词排队：AI 回复期间可继续输入加入待发送队列，结束后自动依次发送*

![Aura 模型与预设管理](docs/images/preview-settings.png)
*模型与预设管理：多预设与主流服务商切换、ChatGPT 订阅（OAuth）授权与模型拉取*

</details>

## 内置服务商预设

| 服务商 | 默认用途 / 说明 | API Key |
| --- | --- | --- |
| DeepSeek | 官方兼容端点 | 必填 |
| OpenAI | 官方兼容端点 | 必填 |
| ChatGPT 订阅（OAuth） | 浏览器授权登录，使用 ChatGPT 订阅额度 | 免 Key |
| Claude（Anthropic） | Anthropic 官方端点 | 必填 |
| Gemini (Google) | Google OpenAI 兼容端点 | 必填 |
| SiliconFlow（硅基流动） | 国内聚合模型端点 | 必填 |
| 通义千问（阿里云百炼） | 阿里云兼容端点 | 必填 |
| 智谱 AI (BigModel) | 智谱开放平台端点 | 必填 |
| Moonshot (Kimi) | 月之暗面兼容端点 | 必填 |
| OpenRouter | 多模型聚合端点 | 必填 |
| Ollama（本地） | 连接本地 `127.0.0.1:11434` | 免 Key |
| 自定义端点 | 任意 OpenAI Chat Completions 兼容接口 | 按接口要求 |

## 权限与隐私说明

- `允许读取曲库`：只读访问本地曲库元数据与当前播放歌曲信息，不修改任何本地音频文件或曲库数据库。
- `允许修改应用行为与界面`：用于在 Salt Player 界面中添加入口、展示助手页面及载入播放队列。
- **数据与密钥安全**：插件不内置任何第三方中转服务器，仅在你主动发送对话时将必要的曲库摘要或检索结果发往你配置的接口地址；API Key、预设配置与对话历史均保存在本机用户目录（`~/.spw-ai-assistant/` 与 SPW 插件数据目录）中，请勿将本地配置文件公开分享。

## 使用提醒

- 本地曲库规模较大时，首次加载或点击「刷新曲库」可能需要短暂索引时间。
- 推荐歌单卡片会在点击「立即播放」时替换 SPW 当前播放队列；可在插件设置中开关「播放推荐歌单时自动切换为列表循环」（默认开启）。

## 安装

1. 前往 [Releases](https://github.com/Justmeowmeow/spw-ai-assistant/releases) 下载最新的 `.spmod` 插件包。
2. 在 Salt Player for Windows 的「设置 → 模组管理」中导入本地插件并启用。
3. 授予`允许读取曲库`和`允许修改应用行为与界面` 两项权限。
4. 在插件设置中点击「模型与预设管理」，选择服务商并填写 API Key（本地 Ollama 可留空），拉取并选择模型、测试连接后保存即可使用。

## 编译方法

需要 **JDK 25**（由 Gradle Toolchain 校验）：

```powershell
.\gradlew.bat plugin
```

编译产物位于 `build/libs/` 目录下（`.spmod` 插件包）。

## 开源协议

本项目基于 [Apache-2.0](LICENSE) 协议开源。
