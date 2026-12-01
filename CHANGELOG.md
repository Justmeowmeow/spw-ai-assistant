# 更新日志（Changelog）

本项目版本号遵循 [SemVer](https://semver.org/) 规范。

## [1.2.3] - 2026-12-02

### 视觉与全样式适配
- **全面适配 SPW 4 种原生窗口样式 × 浅/深色共 8 种外观组合（含自定义壁纸材质）**：
  - 实时读取并复用宿主 `SaltTheme.colors` 全部 7 项动态色值（`highlight` / `text` / `subText` / `background` / `subBackground` / `popup` / `stroke`）与 `06BA` 主内容区叠层，原生适配 **无（None）、亚克力（Acrylic）、云母（Mica）、云母 Alt（MicaAlt）** 各自的浅色/深色玻璃卡片与配色，彻底消除顶部标题栏与内容区之间的色差与接缝；
  - 通过延迟安装的主路由透明隐藏 Hook（将底层 `SharedTransitionLayout` 置为 `alpha(0f)`）使 Aura 画布直接透出 SPW 实时窗口材质，同时完整保留底层曲库页面的滚动位置并与「统计」等第三方插件无冲突共存；
  - 所有设置弹窗、未保存确认框与模型下拉菜单统一采用不透明原生 `popupBg`，确保在亚克力与壁纸背景下文字清晰可读；Markdown 代码块改为自适应半透明底色；
  - 深色模式下输入框光标改为纯白色，大幅提升输入位置辨识度。
- **Antigravity 风格极简输入框与快捷模型切换**：
  - 输入区重设计为两行式大圆角卡片，去掉多余分隔线及底部冗余状态提示文字，右下角采用圆形蓝色右箭头发送按钮；
  - 左下角新增胶囊式当前模型选择器（柔和低对比悬停/展开态）；配置多个可用模型预设时，点击可向上弹出模型菜单一键切换并异步落盘，底部提供直达「管理模型与预设」入口。

### 问题修复与体验优化
- **修复启用插件时 SPW 权限弹窗必弹两次的问题**：将主路由隐藏 Hook 从 `start()` 改为首次打开 Aura 时延迟幂等安装，避免在权限确认弹窗（`EnableModSheet`）关闭前触发 `AppNavigationKt` 热重转换导致弹窗重建重弹。
- **修复「默认推荐歌曲数」出现小数及设置项重复**：SPW 插件设置页由连续浮点滑动条（`seekbar`）改为纯整数档位列表选择（`5 / 10 / 15 / 20 / 25 / 30 / 40 / 50 首`），向后兼容自动取整旧版浮点配置；同时移除「模型与预设管理」弹窗内的重复输入框。
- **修复设置弹窗遮罩截断与浮在原生页面/其他插件上的问题**：移除游离的独立设置层，使设置弹窗严格归属 Aura 页面内部（从模组管理点击时自动切入 Aura 展示，离开时一并关闭），遮罩层 100% 铺满内容区不再留边缝。
- **修复多处细节**：修复深色模式下悬停态 `.copy(alpha = ...)` 误覆盖透明度导致的刺眼高亮白块；修复 Markdown 表格后紧跟空行时段落顶部多出多余换行的问题；精简模组管理中的插件描述（明确标注「支持外接 API Key」）。

### 架构治理与工程自动化
- **版本号单一数据源**：收口至 `build.gradle.kts` 的 `pluginVersion`，由 Gradle 自动生成 `BuildInfo.kt` 并替换 `preference_config.json` 中的版本占位符。
- **模块解耦、异步顺序落盘与诊断日志**：拆分出 `LlmHttpSupport.kt`、`OpenAiResponsesSupport.kt` 与 `EmbeddedChatInput.kt`；新增统一诊断日志 `AuraLog.kt`（支持 `warnOnce` 防 Compose 重组刷屏）；`PluginConfig` 拆分为只读宿主偏好 `HostPreferences` 与一次性旧配置迁移种子；`EmbeddedUiController` 全量改为独立单线程 `spw-ai-embedded-io` 串行异步写盘，彻底消除 UI 线程同步磁盘 IO。
- **数据版本化与仓库内自动化门禁**：为所有本地持久化 JSON 写入 `schemaVersion = 1` 并保持老数据向后兼容；将 `scripts/VerifyComposeAbi.java`、`scripts/verify-abi.ps1` 与 `scripts/package-clean-source.ps1` 纳入仓库，单元测试扩充至 7 组套件。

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
- **架构与性能优化**：
  - 清理全部历史冗余代码，统一本地 JSON 原子持久化，集中维护 SPW 宿主符号（`SpwHostSymbols.kt`），并从 `OpenAiClient.kt` 抽出 `AuraToolRegistry.kt`；
  - 消除配置双写覆盖隐患（API 预设统一由 `presets.json` 管理），为后台流式回调补充 `requestSeq` 防串扰与 `Snapshot.withMutableSnapshot` 线程安全保护；
  - 新增 SSE 流式输出 45ms 合并节流，并将对话列表升级为兼容 SPW `1.19.3.0` ABI 的 `LazyColumn`（流式期间采用非打断 `scrollToItem`），显著降低长回复渲染开销。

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
