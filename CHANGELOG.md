# 更新日志（Changelog）

本项目版本号遵循 [SemVer](https://semver.org/) 规范。

## [1.2.2] - 2026-12-01

### 新功能
- **支持 Sign in with ChatGPT（OAuth 使用 ChatGPT 订阅额度）**（[#1](https://github.com/Justmeowmeow/spw-ai-assistant/issues/1)）：
  - 在「模型与预设管理」新增 **ChatGPT 订阅（OAuth）** 服务商预设，严格按照 OpenAI 官方 SIWC 开源本地应用规范实现 OAuth 2.0 + PKCE 动态客户端注册（`dynamic_agent_client` + 持久化 `ext_agent_host_id` + `chatgpt.tokens.use.direct`）；
  - 采用纯 `java.base` `ServerSocket` 本地回环回调监听（零外部依赖，兼容 SPW 精简运行时），支持浏览器一键授权、自动拉取订阅账号可用模型（`GET /v1/models`）、自动轮换刷新令牌（`refresh_token`）、退出登录，以及未开通/未授予 Plus/Pro 订阅额度权限时的友好中文提示；
  - 新增 OpenAI **Responses API**（`POST /v1/responses`，`store: false`、`stream: true`）流式输出与完整本地曲库 Tool Calling 支持；
  - 授权卡片采用官方 Simple Icons OpenAI `24x24` SVG 矢量图标与翠绿徽章样式。

### 体验优化与修复
- **更新各家服务商默认模型为 2026 最新版本**：`DeepSeek`（`deepseek-flash`）、`OpenAI / ChatGPT`（`gpt-6.2-sol`）、`Gemini`（`gemini-4-hydrogen`）、`SiliconFlow`（`Qwen/Qwen3-32B`）、`通义千问`（`qwen-plus`）、`智谱 AI`（`glm-5`）、`Kimi`（`kimi-k2.6`）、`OpenRouter`（`openai/gpt-6.2-sol`）、`Ollama`（`qwen3:8b`）。
- **预设管理交互优化**：
  - 切换服务商时自动同步默认模型与简短预设名称（如 `DeepSeek`、`ChatGPT`、`Gemini`、`SiliconFlow` 等），不覆盖用户自定义名称；
  - 修复点击「+ 新建预设」时缺少高亮选中反馈的问题。
- **修复检查更新 HTTP 403 限流问题**：改用 GitHub `/releases/latest` 的 `302 Location` 重定向解析最新版本号，不受未认证 `api.github.com` 60 次/小时限流影响，并支持标准 SemVer 版本比较。
- **精简权限、设置项与提示**：
  - 移除设置页多余的「打开 Aura」按钮与 `Ctrl+Alt+A` 快捷键注册，不再申请 `key-bindings` 权限；
  - 启动成功 Toast 精简为「Aura 已启用」。

## [1.2.1] - 2026-12-01

### 品牌与视觉优化
- **正式更名为 Aura**：同步更新插件名称、侧边栏入口、页面标题、设置项文案、弹窗标题、内置 System Prompt、默认推荐歌单名以及 README / LICENSE；同时兼容平滑展示旧版历史对话中的发件人名称。
- **原生顶部间距与标题栏高度对齐**：运行时直接读取 SPW 宿主 `BasicScreenDefaults` 的顶部安全边距与 `56.dp` 标题栏高度，与「音乐库 / 文件夹 / 设置 / 统计」切换时标题垂直位置像素级对齐。
- **侧边栏选中色与设置图标精修**：直接读取 SPW 原生 `LocalSidebarItemStyle` 的 64-bit 选中/悬停色值；重绘顶部设置入口为圆润六齿连续轮廓齿轮图标；统一气泡圆角为 `12.dp`。

### 代码结构重构
- 将原先体量较大的 Compose UI 代码按单一职责拆分为 `AiTheme.kt`、`AiIcons.kt`、`EmbeddedHostNavigation.kt`、`EmbeddedAiScreen.kt`、`EmbeddedChatComponents.kt`、`EmbeddedPlaylistCard.kt`、`EmbeddedSettingsModal.kt` 与 `EmbeddedSettingsDialogs.kt`。

## [1.2.0-beta.1] - 2026-12-01

- 全面迁移至 Salt Player for Windows 原生内嵌 Compose 界面，移除旧版独立 Swing 窗口与 M3U8 导出面板。
- 支持左侧栏 / 顶部标题栏入口实时切换、原生页面切换过渡动画、底层防穿透拦截，以及与 SPW-Listen-Stats / TagWorkbench 等第三方插件路由与单选高亮共存。
- 内置零依赖 Markdown 渲染器（支持自适应列宽表格）与推荐歌单卡片；改为点击「立即播放」后再替换 SPW 播放队列并立即起播，并新增「自动切换为列表循环」配置开关。
- 新增右上角直达插件配置页齿轮按钮、未保存修改二次确认与在线检查更新功能。

## [1.1.0] - 2026-11-30

- 新增多服务商预设、实时模型列表拉取、一键连接测试、SSE 流式输出、Tool Calling 与本地配置/对话持久化。
