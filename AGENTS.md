# AGENTS.md — Aura（SPW AI 音乐助手）项目架构与开发规范

> 本文件是给 AI 编码助手和开发者看的**项目架构、宿主互操作与开发规范**（基于 `v1.3.0`）。
> 修改代码前请先读完；新增功能或适配新版 SPW 时请严格遵守以下分层、ABI、符号集中管理、配置单一数据源与线程规范。
> 如果代码和本文档存在不一致，以代码为准，并**同步更新本文档**。

---

## 1. 项目概述

- **项目名称**：**Aura**（仓库与构建名 `spw-ai-assistant`）
- **类型**：Salt Player for Windows（SPW `1.19.3.0`）创意工坊原生内嵌插件，产物为 `.spmod`
- **宿主 API**：[spw-workshop-api](https://github.com/Moriafly/spw-workshop-api)（公开 API + `CLASS_TRANSFORM` 宿主 Compose UI Hook）
- **插件 ID / 包名**：`com.spw.ai.assistant`（⚠️ 为兼容已有用户配置与历史记录，**不要修改** `PluginId`、包名与 `~/.spw-ai-assistant/` 数据目录）
- **所需权限**：
  - `LIBRARY_READ`（只读曲库元数据与当前播放状态）
  - `CLASS_TRANSFORM`（内嵌原生 Compose 界面、路由/侧栏单选联动、播放队列载入）
  - *（已移除 `KEY_BINDINGS` 权限与全局快捷键）*
- **核心功能**：
  1. 对接多厂商 OpenAI 兼容接口（多预设管理、实时模型拉取、SSE 流式输出、Tool Calling）
  2. 支持 OpenAI 官方 **Sign in with ChatGPT（SIWC）** 开源本地应用 OAuth 2.0 + PKCE 授权，直接使用 ChatGPT Plus / Pro 订阅额度调用 Responses API
  3. 原生内嵌 SPW Compose 界面（浅/深色自动复用 SPW 原生 `SaltTheme.colors`、侧栏/顶栏入口实时切换、与 `SPW-Listen-Stats` / TagWorkbench 等三方插件友好共存）
  4. 基于本地曲库进行音乐品味分析、当前播放问答与智能选歌，生成持久化歌单卡片并一键写入 SPW 当前播放队列起播（可选自动切换列表循环）
  5. 内置零依赖 Markdown（含自适应列宽表格）渲染器与免 API 限流的在线检查更新

---

## 2. 技术栈、构建与 SPW 运行时硬约束

| 项目 | 取值 |
| --- | --- |
| 语言 | Kotlin `2.4.20`（JVM） |
| JDK / 字节码目标 | JDK 25（`jvmToolchain(25)`，`JvmTarget.JVM_25`），Foojay 自动解析 |
| 构建 | Gradle Kotlin DSL + Version Catalog（`gradle/libs.versions.toml`） |
| 宿主插件 | `com.xuncorp.spw.workshop` + `org.jetbrains.kotlin.plugin.compose` |
| 注解处理 | `kapt(libs.spw.workshop.api)` |
| UI | Jetpack / Compose Multiplatform（**`compileOnly` 复用 SPW 宿主运行时**） |
| HTTP / 本地回环 | JDK `java.base` 自带 `HttpURLConnection` 与 `java.net.ServerSocket`（**不引入 OkHttp/Ktor**） |
| JSON | `org.json`（唯一打进 `.spmod` 包的第三方依赖） |
| 测试 | `kotlin("test")` + JUnit Platform |

### 依赖与运行时硬约束（踩坑总结，必须遵守）

1. **`compileOnly` 规则**：`kotlin-stdlib`、`spw-workshop-api`、`compose-runtime`、`compose-foundation`、`compose-ui` 均为 **`compileOnly`**，运行时由 SPW 宿主提供，**严禁改为 `implementation`**。编译参数 `-jvm-default=no-compatibility` 不可删除。
2. **SPW 精简 JRE（`jlink`）模块限制**：
   - SPW `1.19.3.0` 仅打包了 `java.base`、`java.desktop`、`jdk.crypto.ec` 等精简模块，**不包含 `jdk.httpserver`**。
   - **禁止使用 `com.sun.net.httpserver.*`**（运行时会抛出 `NoClassDefFoundError`）；任何本地 HTTP 回调监听（如 OAuth loopback）必须基于纯 `java.base` 的 `java.net.ServerSocket` 实现。
3. **Compose 跨版本 ABI 兼容规则**（编译期 `1.12.0` vs SPW 宿主 `1.19.3.0` 运行时）：
   - **禁止直接调用 `Path()`** 或无参 `PathParser.toPath()`（Compose 1.12 会编译到宿主不存在的 `Path_nonAndroidKt`），必须通过 `AiIcons.kt` 的 `newComposePath()` 及 `toPath(target = newComposePath())` 创建 `Path`。
   - **禁止直接调用 Compose 1.12 的 `LazyColumn`**（新增了 `LazyLayoutCacheWindow` 参数，SPW 1.19.3.0 会报 `NoSuchMethodError`），必须使用 `EmbeddedAiScreen.kt` 中的 `CompatLazyColumn` 桥接宿主 12 参 `LazyDslKt.LazyColumn`。
   - **每次修改 Compose UI 或引入新 Compose API 后，必须执行 `.\scripts\verify-abi.ps1`**（自动执行静态规范检查 + 比对 `.spmod` 与 SPW 宿主归档），确保 `TOTAL MISSING: 0` 且 `TOTAL FORBIDDEN JRE CALLS: 0`。

### 常用命令（PowerShell，在项目根目录执行）

```powershell
.\gradlew.bat test                     # 运行全部单元测试（8 组测试套件）
.\gradlew.bat plugin                   # 构建 .spmod → build/libs/plugin-com.spw.ai.assistant-<version>.spmod
.\scripts\verify-abi.ps1               # 静态规范检查（符号集中/禁 jdk.httpserver）+ Compose ABI 字节码校验
.\scripts\package-clean-source.ps1     # 生成干净 GitHub 源码包并扫描敏感信息（0 泄露才允许输出）
```

---

## 3. 目录结构（28 个主源码文件 + 8 个测试文件 + 3 个校验/打包脚本）

```text
spw-ai-assistant/
├── build.gradle.kts                     # 构建配置、单一版本号源（生成 BuildInfo.kt 与替换资源占位符）、spmod 元数据
├── settings.gradle.kts                  # 仓库与插件解析
├── gradle/libs.versions.toml            # 版本目录
├── README.md / CHANGELOG.md / LICENSE   # 用户文档、更新日志、Apache-2.0
├── AGENTS.md                            # 本文件：架构与开发规范
├── scripts/
│   ├── VerifyComposeAbi.java            # JDK 25 ClassFile 字节码校验器（Compose ABI + 禁 jdk.httpserver）
│   ├── verify-abi.ps1                   # 一键静态规范 + Compose ABI 门禁脚本
│   └── package-clean-source.ps1         # 一键生成干净 GitHub 源码包 + API Key 泄露扫描
└── src/
    ├── main/
    │   ├── kotlin/com/spw/ai/assistant/
    │   │   ├── AiAssistantPlugin.kt         # 入口层：生命周期、宿主偏好监听、设置页静态回调、302 检查更新
    │   │   ├── AuraLog.kt                   # 基础设施层：统一 [Aura] 前缀日志与 warnOnce 防刷屏诊断
    │   │   ├── SpwHostSymbols.kt            # 宿主符号层：集中维护全部 SPW 1.19.3.0 混淆与反射符号
    │   │   ├── EmbeddedUiHooks.kt           # 宿主 Hook 层：AppNavigation/Sidebar/Topbar/Navigator/单选互斥/延迟隐藏主内容
    │   │   ├── SpwPlaybackQueueBridge.kt    # 宿主桥接层：读取当前队列、替换队列起播、追加队列、下一首播放、列表循环切换
    │   │   ├── SpwHostDataBridge.kt         # 宿主桥接层：只读 Room 查询听歌行为（Track/Listen）与创建 SPW 原生歌单
    │   │   ├── EmbeddedUiState.kt           # 状态层：EmbeddedUiController、多会话、流式思考与正文 45ms 节流、异步顺序 IO
    │   │   ├── AiTheme.kt                   # UI 基础层：SpwPalette、实时读取宿主 SaltTheme.colors 7 项动态色板/字体/顶栏高度
    │   │   ├── AiIcons.kt                   # UI 图标层：Aura/齿轮/播放/发送等 Canvas 矢量 + 官方 OpenAI SVG + newComposePath
    │   │   ├── EmbeddedHostNavigation.kt    # UI 导航层：Navigator 联动、侧栏单选同步、左侧栏与顶栏入口组件
    │   │   ├── EmbeddedAiScreen.kt          # UI 主屏层：Aura 主页面壳层、事件防穿透、CompatLazyColumn
    │   │   ├── EmbeddedSessionMenu.kt       # UI 会话层：历史会话搜索过滤、行内重命名、切换、新建与删除面板
    │   │   ├── EmbeddedChatInput.kt         # UI 输入层：Antigravity 风格两行输入框、模型切换、思考强度胶囊与键盘导航
    │   │   ├── EmbeddedSlashCommands.kt     # UI 指令层：`/` 快捷指令注册、中/英/拼音过滤与手绘图标指令面板
    │   │   ├── EmbeddedChatComponents.kt    # UI 对话层：2×2 欢迎快捷卡片、思考指示行、折叠思考过程、编辑重发/复制/重新生成
    │   │   ├── EmbeddedPlaylistCard.kt      # UI 歌单层：持久化推荐歌单卡片（立即播放/追加队列/存为 SPW 歌单/下一首/剔除微调）
    │   │   ├── EmbeddedSettingsModal.kt     # UI 设置层：模型与预设管理弹窗主框架与表单状态
    │   │   ├── EmbeddedSettingsDialogs.kt   # UI 设置子组件：实时拉取模型下拉栏、ChatGPT 授权卡片、未保存确认弹窗
    │   │   ├── MarkdownRenderer.kt          # UI 渲染层：零依赖 Markdown 块解析、行内样式与自适应列宽表格
    │   │   ├── OpenAiClient.kt              # 业务服务层：多协议路由（Chat Completions / Responses / Anthropic）与会话上下文编排
    │   │   ├── LlmHttpSupport.kt            # 业务服务层：共用 HttpURLConnection 传输层与 Chat Completions SSE/思考增量组装器
    │   │   ├── OpenAiResponsesSupport.kt    # 业务服务层：Responses API SSE/思考增量组装器、扁平工具转换与无状态工具循环
    │   │   ├── AnthropicClientSupport.kt    # 业务服务层：Anthropic Messages API SSE/thinking/tool_use 循环与模型拉取
    │   │   ├── AuraToolRegistry.kt          # 业务服务层：内置 System Prompt、7 个曲库/队列/听歌行为工具 Schema/分发、`[TRACKS:]` 兜底
    │   │   ├── ChatGptAuthService.kt        # 业务服务层：OpenAI SIWC OAuth 2.0 + PKCE + ServerSocket 回调 + 令牌轮换
    │   │   ├── LibraryService.kt            # 业务服务层：曲库读取、缓存、画像统计、播放队列与听歌行为摘要、多关键词检索与抽样
    │   │   ├── PluginConfig.kt              # 数据层：ApiProvider（含 ANTHROPIC）、HostPreferences、AiSettings、宿主偏好读写
    │   │   └── LocalDataStore.kt            # 数据层：~/.spw-ai-assistant/ 原子 JSON IO（presets v1 / chat_history v2 多会话与 v1 迁移）
    │   └── resources/
    │       └── preference_config.json       # SPW 插件设置页声明式配置（__PLUGIN_VERSION__ 由 Gradle 自动注入）
    └── test/kotlin/com/spw/ai/assistant/
        ├── AnthropicClientSupportTest.kt    # Claude 原生协议/工具转换/SSE 思考与工具增量/推理捕获单测
        ├── AuraToolRegistryTest.kt          # 7 个工具 Schema/分发/队列与听歌行为/歌单校验/[TRACKS:] 兜底单测
        ├── ChatGptAuthServiceTest.kt        # OAuth/PKCE/Scope/Responses SSE/更新版本比较单测
        ├── EmbeddedUiControllerTest.kt      # 预设异步落盘/多会话/歌单卡片微调/上下文回滚/偏好同步/发送守卫单测
        ├── LibraryServiceTest.kt            # 曲库缓存/画像/检索/抽样单测
        ├── LocalDataStoreTest.kt            # 预设/多会话持久化、v1→v2 迁移与 reasoning 字段单测
        ├── MarkdownRendererTest.kt          # Markdown 块解析与表格边界单测
        └── OpenAiClientTest.kt              # 端点解析/模型列表/SSE/降级提案单测
```

> 所有源码均位于 `com.spw.ai.assistant` 包下，按单一职责拆分；**防膨胀拆分阈值**：单个源文件接近 **600 行**，或需要新增**第 3 种 LLM 原生协议 / 新业务领域（如多会话、歌词分析）**时，必须按职责抽离策略接口或子模块，避免产生上帝类。

---

## 4. 分层架构与依赖方向

```mermaid
flowchart TD
    Host["SPW 宿主 / WorkshopApi / SaltTheme"]
    Pref["preference_config.json<br/>设置页按钮 on_click"]

    subgraph Entry["入口与宿主互操作层"]
        Plugin["AiAssistantPlugin"]
        Hooks["EmbeddedUiHooks"]
        Symbols["SpwHostSymbols<br/>（唯一混淆符号表）"]
        Bridge["SpwPlaybackQueueBridge"]
    end

    subgraph UI["Compose 表现层 & 状态层"]
        State["EmbeddedUiState<br/>(requestSeq / Snapshot / 45ms 节流)"]
        Screen["EmbeddedAiScreen · Chat · Playlist · Markdown"]
        Settings["EmbeddedSettingsModal · Dialogs"]
        Theme["AiTheme · AiIcons · EmbeddedHostNavigation"]
    end

    subgraph Domain["业务服务层（纯 JVM，无 Compose/Swing 依赖）"]
        Client["OpenAiClient · LlmHttpSupport · OpenAiResponsesSupport"]
        Tools["AuraToolRegistry"]
        Auth["ChatGptAuthService"]
        Library["LibraryService"]
    end

    subgraph Data["配置与持久化层"]
        Config["PluginConfig<br/>SPW config.json（仅宿主偏好）"]
        Store["LocalDataStore<br/>~/.spw-ai-assistant/*.json（原子 IO）"]
    end

    Host --> Plugin
    Pref --> Plugin
    Plugin --> Hooks
    Plugin --> State
    Hooks --> Symbols
    Theme --> Symbols
    Bridge --> Symbols
    Screen --> State
    Settings --> State
    State --> Client
    State --> Auth
    State --> Library
    State --> Bridge
    State --> Store
    State --> Config
    Client --> Tools
    Tools --> Library
    Auth --> Store
```

### 依赖边界（必须遵守）

- **只能自上而下依赖**：入口/Hook 层 → Compose 表现/状态层 → 业务服务层 → 数据层。
- **服务层（`OpenAiClient` / `OpenAiResponsesSupport` / `AuraToolRegistry` / `ChatGptAuthService` / `LibraryService`）禁止引用任何 Compose 或 Swing 类**，统一通过回调（`onStatus` / `onDelta` / `onProposal` / `isCancelled`）向状态层汇报。
- `OpenAiClient` 不直接读 `PluginConfig` 或 `ChatGptAuthService`，由调用方传入 `AiSettings` 及可注入的 `chatGptTokenProvider` lambda（保证离线单测）。
- `LibraryService` 是唯一调用 `WorkshopApi.library` / `WorkshopApi.playback` 的类；`PluginConfig` 是唯一调用 `WorkshopApi.manager.createConfigManager()` 的类。
- `WorkshopApi.ui.toast` 只允许在入口层与状态/表现层调用，且必须用 `runCatching` 兜底。

---

## 5. SPW 宿主符号与 Hook 互操作规范（核心）

### 5.1 `SpwHostSymbols.kt` 单一符号表规范

- **硬性约定**：所有 SPW 1.19.3.0 混淆类名、方法名、字段名以及内部反射类路径，**必须集中声明在 `SpwHostSymbols.kt` 中**。
- **严禁**在 `AiTheme.kt`、`EmbeddedHostNavigation.kt`、`EmbeddedUiHooks.kt`、`SpwPlaybackQueueBridge.kt` 或任何新增文件中散落硬编码 `\uXXXX` 混淆字面量。
- 未来适配 SPW 1.20.x 等新版本时，统一按 `SpwHostSymbols.kt` 中的分组逐项核对更新：
  1. 主导航叠加层：`MAIN_SURFACE_CLASS (0525)`、`NAV_CONTENT_CLASS (092C)`、`NAV_CONTENT_SINGLETON_CLASS (024E)`
  2. 侧栏入口与单选样式：`SIDEBAR_CLASS (0B1A)`、`SIDEBAR_ITEM_LAYOUT_CLASS (04CC)`、`SIDEBAR_ITEM_STYLE_CLASS (098C)`
  3. 顶栏入口：`CAPTION_BUTTONS_CLASS (0A88)`、`DEBUG_CAPTION_BUTTON_CLASS (0755)`
  4. 原生主题与顶栏高度：`SALT_THEME_CLASS (02B0)`、`SaltColors (0374)`、`SALT_TEXT_STYLES_HOLDER_CLASS (02B6)`、`BASIC_SCREEN_DEFAULTS_CLASS (0F51)`
  5. 播放队列桥接：`PISCES_MEDIA_ITEM_CLASS`、`PLAYBACK_CONTROLLER_CLASS`、`PLAYBACK_MODE_CLASS`、`STATE_FLOW_CLASS`

### 5.2 UI 视觉与路由互操作规范

- **主题与尺寸原生复用**：
  - 暗黑模式运行时优先通过 `rememberHostSaltColors()` 读取宿主 `SaltTheme.colors`（`02B0.\u0528` → `0374`：`background = #FF202020`、`subBackground = #08FFFFFF` 叠底 ≈ `#272727`、`text`、`subText`），兜底色板与 Markdown 代码块底色一律保持中性炭灰，**禁止引入蓝灰偏色**；
  - 侧栏选中/悬停底色通过 `rememberHostSidebarBgColors()` 读取 `LocalSidebarItemStyle (04CC)` 的精确 64-bit `Color`（读取期间临时置位 `EmbeddedUiHooks.bypassSidebarStyleMask = true`）；
  - 页面顶部安全边距与标题栏高度通过 `rememberHostScreenHeaderMetrics()` 实时读取 `BasicScreenDefaults (0F51)`（`56.dp`），禁止写死魔法 `top` 间距。
- **第三方插件共存与单选互斥**：
  - 主页面叠加在 `AppNavigation`（`priority = 100`，位于默认 `50` 的三方插件之下）；
  - `Navigator`（`navigate` / `replace` / `back` / `forward`）Hook 使用 `priority = 200`（高于 `SPW-Listen-Stats` 的 `100`），自发同路由协商时通过 `isSelfNavigationDispatching = true` 避免误关闭自身；
  - SPW 禁止对 `@Composable` 使用 `hookMethod`，侧栏单选互斥通过 Hook 非 Composable 的 `SidebarItemStyle (098C)` 四个方法 + `nudgeHostNavBackStack()` 触发重绘实现。
- **事件防穿透**：`EmbeddedAiScreen` 最外层使用 `.pointerInput(Unit)` 在 `PointerEventPass.Final` 消费未处理事件，防止点击/拖动穿透到底层曲库列表。
- **播放队列载入**：`SpwPlaybackQueueBridge.playTracks()` 必须严格遵循 SPW 原生三步起播序列：`setPlaybackQueue(list, safeIndex)` → `prepare()` → `play()`，确保切换歌单后立即起播而非停在暂停态；读取 `StateFlow.value` 时必须通过公开接口 `kotlinx.coroutines.flow.StateFlow.getValue()` 反射调用。

---

## 6. 配置与本地存储规范（单一数据源）

为彻底消除早期双写配置导致的覆盖风险，当前严格划分职责：

| 数据源 | 位置 | 唯一职责 | 读写规则 |
| --- | --- | --- | --- |
| **API 预设** | `~/.spw-ai-assistant/presets.json` | 多组 API 预设的 `providerId / baseUrl / apiKey / model / systemPrompt` 及 `activePresetId` | **唯一数据源**，由 `LocalDataStore` 维护，至少保留 1 组；仅首次无此文件时调用 `PluginConfig.loadLegacySeed()` 种子初始化 |
| **SPW 宿主偏好** | SPW 插件目录 `config.json` | 仅管理 `preference_config.json` 暴露的 3 个开关/滑块：`ui.show_sidebar_entry`、`playback.auto_list_loop`、`playlist.default_count` | 由 `PluginConfig.loadHostPreferences()` / `readHostPreferences()` 读写并缓存在 `EmbeddedUiController.hostPreferences`；**禁止**反向同步覆盖 `presets.json` |
| **ChatGPT OAuth 凭据** | `~/.spw-ai-assistant/chatgpt_auth.json` | 持久化 `extAgentHostId` (`urn:uuid:...`)、已验证签发的 `clientId` (`oaiapp_...`)、轮换令牌与账号信息 | 复用 `LocalDataStore.readJsonObject` / `writeJsonAtomic`；**仅在 `oauth/token` 换令牌成功后落盘 `clientId`** |
| **对话与歌单卡片历史** | `~/.spw-ai-assistant/chat_history.json` | `llmHistory`（上限 20 条纯文本）与 `displayMessages`（上限 80 条，含持久化歌单卡片） | `LocalDataStore.writeJsonAtomic` 原子写入，读取容错降级 |

### 持久化与向后兼容统一约定

- 所有本地 JSON 读写**一律复用** `LocalDataStore.defaultDataDir()`、`LocalDataStore.readJsonObject()`、`LocalDataStore.writeJsonAtomic()`（先写 `.tmp` 再 `ATOMIC_MOVE`），**禁止**在其它模块重复造轮子。
- **Schema 版本与向后兼容**：所有本地持久化 JSON（`presets.json`、`chat_history.json`、`chatgpt_auth.json`）均写入 `schemaVersion = 1`；后续演进只允许向后兼容地新增带默认值字段，严禁破坏老版本用户数据文件。
- 读取任何本地 JSON 出错一律容错降级为默认值，不得抛出异常导致插件崩溃。

---

## 7. 线程模型、Compose Snapshot 与流式性能规范

| 线程 | 用途 | 规则 |
| --- | --- | --- |
| **UI / 组合线程** | Compose 渲染与交互 | 严禁任何同步磁盘/网络 IO（包括 `start()`、`init`、设置面板打开、预设保存/删除、播放歌单与发送消息）；宿主偏好统一读取内存缓存 `hostPreferences` |
| `spw-ai-embedded-worker`（单线程 `executor`） | 对话请求与 Tool Loop | 同一时间只跑一个对话任务；`isBusy` 时拒绝并发发送 |
| `spw-ai-embedded-io`（单线程 `ioExecutor`） | 预设、默认曲目数与对话历史落盘 | 串行 FIFO 写盘，既不阻塞 UI 线程，又彻底杜绝并发写覆盖竞态 |
| `spw-ai-embedded-aux`（缓存线程池 `auxExecutor`） | 预加载曲库、测试连接、拉取模型、OAuth 浏览器登录、初始读盘 | 所有线程均设为 `isDaemon = true`，`dispose()` 中统一 `shutdownNow()` |

### 强制并发与性能约定

1. **Snapshot 线程安全**：任何后台线程写入 Compose `mutableStateOf` / `mutableStateListOf` 时，**必须**通过 `EmbeddedUiController.updateUiState { ... }`（内部使用 `Snapshot.withMutableSnapshot`）原子提交，禁止裸写。
2. **请求序号防串扰（`requestSeq`）**：每次 `sendMessage` 递增 `AtomicLong requestSeq`；`stopCurrentRequest()`、`clearConversation()`、`dispose()` 均递增序号并置位 `cancelledFlag` + `cancelActiveConnection()` + `currentTask?.cancel(true)`，所有异步回调先检查 `isStale()` 丢弃过期结果。
3. **SSE 流式 45ms 合并节流**：`onDelta` 首帧立即刷新，其后按 `STREAM_FLUSH_INTERVAL_MS = 45L` 合并更新 UI，结束时以最终完整文本覆盖落盘，避免每秒 40–100 次全量重解析 Markdown。
4. **对话列表虚拟化与防抖动滚动**：对话列表使用 `CompatLazyColumn` + `items(visibleMessages, key = { it.id })`；流式期间使用即时 `scrollToItem`，非流式新消息到达时再使用 `animateScrollToItem`。

---

## 8. 业务服务与协议规范

### 8.1 LLM 客户端（`OpenAiClient` / `OpenAiResponsesSupport` / `AuraToolRegistry`）

- **双协议路由**：
  - 常规 OpenAI 兼容服务商：走 `POST /chat/completions`（`stream=true`，最多 6 轮 Tool Calling，不支持工具时自动降级为 `runFallbackMode` + `[TRACKS:]`）；
  - `ApiProvider.CHATGPT_SUBSCRIPTION`：走 OpenAI **Responses API**（`POST https://api.openai.com/v1/responses`，必须设置 `"store": false`、`stream: true`，使用扁平化 `tools` schema 与 `function_call` / `function_call_output` 无状态多轮回传），遇到 `401` 自动强制刷新 OAuth Token 并重试一次。
- **模型列表兼容**：`parseModelIds()` 同时兼容标准 `data[].id`、SIWC `models[].slug`（自动过滤 `visibility == "list"`）与 Ollama `models[].name`。
- **内置 5 个曲库工具**（统一注册于 `AuraToolRegistry`）：`get_library_summary`、`get_current_playing`、`search_tracks`、`sample_tracks`、`propose_playlist`。工具返回条数严格限制（`1..80`），提示词强制禁止编造不存在的曲目或 `#编号`。

### 8.2 Sign in with ChatGPT（`ChatGptAuthService`）

- 严格遵循 [OpenAI SIWC 开源本地应用文档](https://developers.openai.com/siwc/token-sharing-open-source)：
  - 首次动态注册发送 `client_id=dynamic_agent_client` + `agent_name_hint` + 持久化 `ext_agent_host_id` + `resource=https://api.openai.com/v1` + `scope=openid profile email offline_access resource.invoke chatgpt.tokens.use.direct`；
  - 重授权复用已保存的 `oaiapp_...` `client_id` 并省略 `agent_name_hint`；
  - 回环监听使用 `127.0.0.1:0` 动态端口 + 纯 `ServerSocket`，仅处理 `GET /callback`，解析查询参数时保留字面 `+` 防止破坏授权码，优先读取 `issued_client_id`（回退 `client_id`）；
  - 校验 `scope` 包含 `chatgpt.tokens.use.direct`，对无 Plus/Pro 订阅或未授权额度的账号给出清晰中文提示；
  - `refresh_token` 为单次轮换令牌，`getValidAccessToken()` 加 `@Synchronized` 防止并发刷新竞态，刷新请求不携带 `scope`。

### 8.3 检查更新规范（`AiAssistantPlugin.checkForUpdates`）

- **禁止**直接请求未认证的 `api.github.com/repos/.../releases/latest`（易在代理 IP 下触发 60 次/小时 `HTTP 403` 限流）。
- 统一请求 `https://github.com/Justmeowmeow/spw-ai-assistant/releases/latest`（`instanceFollowRedirects = false`），从 `302 Location` 提取 `/releases/tag/<tag>`，并通过 `isRemoteNewer()` 做标准 SemVer 比较。

---

## 9. 编码、文案与安全规范

- **语言与文案**：面向用户的 UI、Toast、错误提示及给 LLM 的 System Prompt / 工具描述全部使用简体中文；代码标识符英文；注释仅解释“为什么”。
- **品牌名**：面向用户统一称呼为 **Aura**（`ChatBubble` 兼容将历史记录中的 `"AI 音乐助手"` 平滑显示为 `"Aura"`）。
- **默认模型与预设名**：各 `ApiProvider` 同步维护 `defaultModel`（2026 最新稳定模型 ID）与 `shortPresetName`；切换服务商时自动更新默认模型与未自定义的默认预设名称。
- **日志与失败可观测性**：统一使用 `AuraLog`（`[Aura]` 前缀）；宿主 Hook 安装或反射读取失败时必须通过 `AuraLog.warn` / `AuraLog.warnOnce` 输出诊断信息，禁止完全静默吞掉异常，同时禁止打印任何 API Key、OAuth Token 或隐私内容。
- **安全**：API Key 与 OAuth Token 仅本地明文保存于 `~/.spw-ai-assistant/`，**严禁**写入日志、异常消息、对话记录或 GitHub 源码包；Key 输入框必须默认遮掩（`PasswordVisualTransformation`）。

---

## 10. 常见扩展 Checklist

### 10.1 新增模型厂商
1. 在 `PluginConfig.kt` 的 `ApiProvider` 枚举中新增项（定义 `id`、`displayName`、`defaultBaseUrl`、`defaultModel`、`requiresApiKey`、`shortPresetName`，`CUSTOM` 保持在最后）。
2. 在 `OpenAiClientTest` / `ChatGptAuthServiceTest` 补充 `effectiveBaseUrl()` / `requiresApiKey()` 断言。
3. 同步更新 `README.md`。

### 10.2 新增本地曲库 LLM 工具
1. 在 `LibraryService` 实现业务方法（返回中文纯文本并限制条数上限）。
2. 在 `AuraToolRegistry.buildChatCompletionToolsSchema()` 声明 schema，并在 `executeTool()` 中解析参数、回调 `onStatus` 与调用服务方法（Responses API 会自动经 `convertToolsToResponsesFormat()` 转换）。
3. 视需要更新 `buildSystemPrompt()`，并在 `AuraToolRegistryTest` 补充单元测试。

### 10.3 新增设置页配置项 / 按钮
1. 偏好开关/滑块：在 `preference_config.json` 声明 → 在 `PluginConfig` 添加 `KEY_*` 与 `HostPreferences` 字段及读写逻辑 → 在 `AiAssistantPlugin.configListener` 中同步到 `EmbeddedUiController`。
2. 静态回调按钮：在 `AiAssistantPlugin.companion` 添加 `@JvmStatic @JvmName("xxx")`，**切勿修改已有方法的全限定名**（`preference_config.json` 通过反射调用）。

### 10.4 适配新版本 SPW
1. 使用 JDK `ClassFile` / `javap` 核对新版本 SPW 归档中 `SpwHostSymbols.kt` 的所有混淆类/方法/字段名并更新。
2. 执行 `.\gradlew.bat test plugin` 并运行 `.\scripts\verify-abi.ps1`，确认 `TOTAL MISSING: 0` 与 `TOTAL FORBIDDEN JRE CALLS: 0`。
3. 实机验证浅/深色背景无缝对齐、顶部标题高度对齐、侧栏单选互斥、三方插件切换与歌单起播。

---

## 11. 版本发布与干净源码包规范

- **单一版本号源**：只需修改 `build.gradle.kts` 顶部的 `val pluginVersion = "x.y.z"`（必须为标准三段式 SemVer，满足 PF4J 校验）：
  - `version` 与 `spmod { PluginVersion }` 自动复用该常量；
  - `generateBuildInfo` 任务自动生成 `BuildInfo.VERSION` / `BuildInfo.USER_AGENT`（供 `AiAssistantPlugin` 与 `ChatGptAuthService` 使用）；
  - `processResources` 自动将 `preference_config.json` 中的 `__PLUGIN_VERSION__` 替换为当前版本号。
- 同步更新 `CHANGELOG.md`。
- 执行 `.\scripts\package-clean-source.ps1` 自动生成干净 GitHub 源码包（自动排除 `build/`、`.gradle/`、`.idea/`、`.git/`、`.kotlin/`、`out/`、`logs/`、`*.spmod`、`*.log`、`*.hprof`、`*.zip`、`config.json`、`presets.json`、`chat_history.json`、`export_history.json`、`chatgpt_auth.json`、`local.properties`，并强制扫描确保 `0` 处 API Key 泄露）。
