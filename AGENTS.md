# AGENTS.md — Aura（SPW AI 音乐助手）项目架构与开发规范

> 本文件是给 AI 编码助手和开发者看的**项目架构、宿主互操作与开发规范**（基于 `v1.4.0` 与当前未发布改动）。
> 修改代码前请先读完；新增功能或适配新版 SPW 时请严格遵守以下分层、ABI、符号集中管理、配置单一数据源与线程规范。
> 如果代码和本文档存在不一致，以代码为准，并**同步更新本文档**。

---

## 1. 项目概述

- **项目名称**：**Aura**（仓库与构建名 `spw-ai-assistant`）
- **类型**：Salt Player for Windows（当前适配目标 SPW `1.20.0`）创意工坊原生内嵌插件，产物为 `.spmod`；离线门禁通过，实机交互待验收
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
| 宿主 API / Compose 编译依赖 | Workshop API `0.1.0-dev25` / Compose Multiplatform `1.13.0`；Kotlin 与 Compose Compiler 均为 `2.4.20` |
| 宿主插件 | `com.xuncorp.spw.workshop` + `org.jetbrains.kotlin.plugin.compose` |
| 注解处理 | `kapt(libs.spw.workshop.api)` |
| UI | Jetpack / Compose Multiplatform（**`compileOnly` 复用 SPW 宿主运行时**） |
| HTTP / 本地回环 | JDK `java.base` 自带 `HttpURLConnection` 与 `java.net.ServerSocket`（**不引入 OkHttp/Ktor**） |
| JSON | `org.json`（唯一打进 `.spmod` 包的第三方依赖） |
| 测试 | `kotlin("test")` + JUnit Platform |

### 依赖与运行时硬约束（踩坑总结，必须遵守）

1. **`compileOnly` 规则**：`kotlin-stdlib`、`spw-workshop-api`、`compose-runtime`、`compose-foundation`、`compose-ui` 均为 **`compileOnly`**，运行时由 SPW 宿主提供，**严禁改为 `implementation`**。编译参数 `-jvm-default=no-compatibility` 不可删除。
2. **SPW 精简 JRE（`jlink`）模块限制**：
   - SPW 使用精简 JRE（`java.base`、`java.desktop`、`jdk.crypto.ec` 等），不得假设包含 `jdk.httpserver`。
   - **禁止使用 `com.sun.net.httpserver.*`**（运行时会抛出 `NoClassDefFoundError`）；任何本地 HTTP 回调监听（如 OAuth loopback）必须基于纯 `java.base` 的 `java.net.ServerSocket` 实现。
3. **Compose 跨版本 ABI 兼容规则**（编译期 `1.13.0` 与宿主发行包运行时需逐项比对）：
   - **禁止直接调用 `Path()`** 或无参 `PathParser.toPath()`（Compose 1.12 会编译到宿主不存在的 `Path_nonAndroidKt`），必须通过 `AiIcons.kt` 的 `newComposePath()` 及 `toPath(target = newComposePath())` 创建 `Path`。
   - **禁止直接调用 Compose 1.12 的 `LazyColumn`**（新增了 `LazyLayoutCacheWindow` 参数，SPW 1.19.3.0 会报 `NoSuchMethodError`），必须使用 `EmbeddedAiScreen.kt` 中的 `CompatLazyColumn` 桥接宿主 12 参 `LazyDslKt.LazyColumn`。
   - **每次修改 Compose UI、宿主桥接或引入新 Compose API 后，必须执行 `.\scripts\verify-abi.ps1`**（完整检查需传 `-RequireHost` 并显式核实宿主归档；缺宿主时普通模式会跳过），确保 `TOTAL MISSING: 0`、`TOTAL FORBIDDEN JRE CALLS: 0` 与 `TOTAL HOST SYMBOL FAILURES: 0`。任何一项非零都不可视为通过。

### 常用命令（PowerShell，在项目根目录执行）

```powershell
.\gradlew.bat test                     # 运行全部 JVM 单元测试
.\gradlew.bat plugin                   # 构建 .spmod → build/libs/plugin-com.spw.ai.assistant-<version>.spmod
.\scripts\verify-abi.ps1 -RequireHost  # 完整门禁；必要时显式传入 -SpwHostArchive
.\scripts\package-clean-source.ps1     # 生成干净 GitHub 源码包并扫描敏感信息（0 泄露才允许输出）
```

---

## 3. 源码职责与目录

源码保持在 `src/main/kotlin/com/spw/ai/assistant/` 根包内，不为拆文件更换插件包名。下面按职责维护，不固定文件或工具数量：

| 职责 | 主要文件 |
| --- | --- |
| 生命周期、宿主 Hook、主题与符号 | `AiAssistantPlugin`、`EmbeddedUiHooks`、`EmbeddedHostNavigation`、`AiTheme`、`AiIcons`、`SpwHostSymbols` |
| 宿主端口与实现 | `AuraHostActions`、`SerializedHostActions`、`SpwPlaybackQueueBridge`、`SpwHostDataBridge`、`SpwLibraryFolderBridge`、`SpwMetadataBridge`、`SpwLibraryMaintenanceBridge` |
| 对话生命周期与状态投影 | `ConversationCoordinator`、`StreamingReplyBuffer`、`EmbeddedUiState` |
| 协议与传输 | `OpenAiClient`、`LlmHttpSupport`、`OpenAiResponsesSupport`、`AnthropicClientSupport` |
| 工具契约、操作执行与曲库 | `AuraToolSchemas`、`AuraToolRegistry`、`AuraToolPreparation`、`AuraFolderTools`、`AuraMetadataTools`、`AuraLibraryMaintenance`、`AuraPlaylistTransfer`、`AuraCoverTools`、`TrackFileAccess`、`ToolTimer`、`HostActionService`、`LibrarySnapshot`、`LibraryService` |
| 本地文件与认证 | `VersionedJsonDocument`、`LocalDataStore`、`PluginConfig`、`ChatGptAuthService` |
| 表现层 | `EmbeddedAiScreen`、`EmbeddedChatInput`、`EmbeddedInputMenus`、`EmbeddedOverlay`、`EmbeddedMusicArtwork`，以及已有会话、消息、歌单、设置与 Markdown 组件 |
| 外部接入 | `LocalBridgeServer`、Rust `cli/src/{main,bridge,mcp}.rs`、兼容转发 `cli/aura.py` / `cli/aura.cmd` |

`scripts/verify-abi.ps1` 与 `VerifyComposeAbi.java` 负责静态检查、直接 Compose ABI、集中宿主符号与 Hook 调用位置比对。校验从 `.spmod` 读取符号值，只解析宿主字节码，不初始化宿主类。`src/test/`、`scripts/VerifyHostSymbolsTest.java` 与 `cli/test_aura.py` 负责离线回归；`gradlew test` 同时运行校验器夹具。JVM 测试数据统一写入 `.tmp/test-data/`，过程脚本和基线放在 `.tmp/`，不得放入干净源码包。遵守本机临时文件与回收站规则，不自动清理用户数据。

单个源文件接近 **600 行**时检查职责是否混杂；出现独立业务领域时再考虑抽离接口、策略或组件。行数是检查信号，不是拆文件指标；局部状态、小型纯函数优先与使用方放在一起，保留可注入端口。已有 `EmbeddedUiState` 仍较大，后续拆分需逐步完成，不混入全部行为重写。

---

## 4. 分层架构与依赖方向

```mermaid
flowchart TD
    UI[Compose UI] --> Projection[EmbeddedUiController 状态投影]
    Root[AiAssistantPlugin 显式组装] --> Tools
    Root --> Projection
    Bridge[LocalBridgeServer 对话] --> Projection
    Bridge --> Tools
    Projection --> Conversation[ConversationCoordinator]
    Conversation --> Engine[ConversationEngine / OpenAiClient]
    Engine --> Protocol[既有协议 Runner / 请求独占传输]
    Engine --> Tools[AuraToolRegistry / AuraToolSchemas]
    Projection --> Actions[HostActionService]
    Tools --> Actions
    Tools --> Library[LibraryService / LibrarySnapshot]
    Actions --> Port[AuraHostActions]
    Port --> Host[SPW Bridges / SpwHostSymbols]
    Projection --> Store[LocalDataStore / VersionedJsonDocument]
    Projection --> Auth[ChatGptAuthService]
    Projection --> Catalog[ModelCatalog 模型列表与连接测试]
    Auth --> Document[VersionedJsonDocument]
```

### 依赖边界（必须遵守）

- **只能自上而下依赖**：入口/Hook 层 → Compose 表现/状态层 → 业务服务层 → 数据层。
- **服务层（`OpenAiClient` / `OpenAiResponsesSupport` / `AuraToolRegistry` / `ChatGptAuthService` / `LibraryService`）禁止引用任何 Compose 或 Swing 类**，统一通过回调（`onStatus` / `onDelta` / `onProposal` / `isCancelled`）向状态层汇报。
- `OpenAiClient` 不直接读 `PluginConfig` 或 `ChatGptAuthService`，由调用方传入 `AiSettings` 及可注入的 `chatGptTokenProvider` lambda（保证离线单测）。
- 入口显式创建并注入同一个根 `AuraToolRegistry`；控制器通过 `ModelCatalog` 与 `ConversationEngine` 使用模型能力，不经具体 `OpenAiClient` 查找宿主服务。Bridge 直接使用根注册表的快照视图，对话仍复用控制器与协调器。只有根注册表拥有定时器/操作服务的关闭权，临时快照视图关闭不能停用全局服务。
- 工具标签、schema、常规曲库依赖和读写判定在 `AuraToolSchemas` 同处声明，导出的 JSON 是独立副本；不要新增另一份读工具名单或标签表。准备后的领域命令仍负责冻结目标、确认预览与实际无变更路径，不能用 schema 取代目标验证。
- 本地 Bridge 最多 8 个活动连接、不排队；过载返回 503。请求头与正文共用 15 秒读取期限，拒绝重复头、传输编码及错误/截断长度；停用主动关闭所有套接字。UI 辅助任务最多 4 个线程、16 个等待项，拒绝时恢复 busy 状态并反馈；不在 UI/accept 线程代跑阻塞任务。
- 曲库与播放查询留在 `LibraryService`；宿主变更经可注入的 `AuraHostActions` 与集中桥接实现，UI 不直接调用具体播放桥。宿主配置由 `PluginConfig` 持有，入口层可注册配置监听。
- `ConversationCoordinator` 是 UI/Bridge 共用的准入、取消、超时、上下文与结果提交权威；`EmbeddedUiController` 只负责状态投影、会话呈现与异步持久化调度。`OpenAiClient` 不持有长期对话历史，按请求接收历史并返回本轮结果，裁剪、恢复和回滚统一由协调器管理。协议 Runner 与请求传输不引用 Compose。
- 协调器私有锁只保护请求与历史，不向控制器暴露通用同步入口，回调在锁外调用。控制器自有锁保护会话、配置和状态投影，并核对当前展示请求身份；切会话、取消和关闭先撤销旧投影资格，丢弃迟到回调。不得持锁等待 IO 或反向在协调器锁内调用控制器。
- `HostActionService` 保存冻结的可执行命令、状态与结果；确认只提交已登记 ID，不信任卡片中的 `argsJson`。`SerializedHostActions` 在根注册表组装时创建一次，快照注册表共享同一实例与服务，写操作串行、读查询可并发。装饰器显式实现端口，新增宿主方法必须明确读写性质；不得为新增写方法提供绕过串行边界的默认实现。操作状态统一通过订阅在操作锁外通知，UI 订阅投影当前卡片，关闭时解除订阅。
- 可执行闭包与展示记录分开保存：认领后移出服务，仅本次执行栈保留；取消、过期、容量淘汰及关闭立即释放。单个到期调度线程主动处理过期，不依赖用户再次查询；淘汰待确认操作时通知卡片失效。等待写锁的确认在取得锁后检查关闭状态，已经进入宿主的操作不承诺可撤回。JVM Error 继续传播，执行已开始时保存 UNKNOWN，验证阶段失败保存 FAILED，不能留下永久 EXECUTING。
- UI 操作订阅投影完整 `PendingHostAction`（含 `metadataResult`）到显示消息与来源会话，再经原 FIFO 保存。切换会话后也更新原会话，不只复制 status/message；历史记录不包含可执行闭包。播放读取错误和 ABI 链接故障明确标为不可用，不能伪装成无歌曲或已暂停；非链接类 JVM Error 不降级。
- `AuraToolPreparation` 统一即时/延迟操作的参数、目标绑定与高风险规则，生成 `PreparedToolCall`；执行函数不重复嵌套确认。新增工具需明确读写性质、目标是安排时选定还是到期查询，并覆盖延迟执行。曲目按身份绑定，不能到期重解读旧编号；队列位置与删除范围变化时拒绝执行。高风险任务确认后才安排，倒计时从确认成功开始，提案有效期不作为已批准任务的执行期限。
- `ToolTimer` 由根工具注册表创建，快照注册表共用，控制器 dispose 时关闭。支持所有已注册业务工具的单次延迟执行（自身除外）；start 新增任务，replace 按 ID 显式替换等待任务，不隐式覆盖。最多 16 项活动任务、保留 64 项记录。一个计时线程仅派发，两条工作线程执行；写操作先进入同一 `HostActionService.mutate` 再认领，等待写锁期间仍可取消；查询不占宿主写锁。宿主 IO 不持定时器状态锁，已开始调用不可撤回，不自动重试。结果在锁外通知并追加到来源会话，Bridge 可按任务 ID 查询。计时器不认识具体业务工具、不持久化、不重新调用模型；切会话和结束请求不取消任务，退出/停用取消等待任务。保持这个小型执行边界，不引入持久化工作流、循环日程或脚本运行器。SPW 1.20 的 `SleepTimer` 未发现已接通的播控入口，本功能由插件计时。
- `LibrarySnapshot` 是单次请求编号的解释依据。所有返回编号的查询与后续选曲均使用同一快照；跨刷新验证 ID + 规范化路径且目标唯一，禁止悄悄忽略无效编号。独立 CLI 请求之间尚无快照令牌协商，不能宣称编号跨任意请求永远稳定。
- `WorkshopApi.ui.toast` 只允许在入口层与状态/表现层调用，且必须用 `runCatching` 兜底。

---

## 5. SPW 宿主符号与 Hook 互操作规范（核心）

### 5.1 `SpwHostSymbols.kt` 单一符号表规范

- **硬性约定**：所有 SPW 混淆类名、方法名、字段名以及内部反射类路径，**必须集中声明在 `SpwHostSymbols.kt` 中**。
- **严禁**在 `AiTheme.kt`、`EmbeddedHostNavigation.kt`、`EmbeddedUiHooks.kt`、`SpwPlaybackQueueBridge.kt` 或任何新增文件中散落硬编码 `\uXXXX` 混淆字面量。
- `SpwHostSymbols.readGetter` 仅供已确认语义的只读 getter 使用，目前用于队列模式及曲目包装对象。优先精确名称与返回类型，名称失效后只接受唯一的同返回类型无参实例方法；排除 Object、静态、桥接及合成方法。候选按实际 Class 缓存，不扫描宿主全包。零候选或多个候选均抛出异常，由原桥接故障边界报告；不得将此回退用于同类型多个语义属性、写操作或构造器。
- 离线校验器维护描述符、字段类型及 Hook 调用位置契约，引用产物符号表中的值；新增符号未纳入契约时检查失败。校验验证结构，不能证明同签名成员的业务语义；颜色、标题/路径等同类型属性仍需人工核对，不能用候选顺序猜测。当前没有引入版本映射框架或全宿主运行时扫描。
- 后续适配新版本时，统一按 `SpwHostSymbols.kt` 中的分组逐项核对更新；具体混淆值以符号表为准：
  1. 主导航叠加层：`MAIN_SURFACE_CLASS`、`NAV_CONTENT_CLASS`、`NAV_CONTENT_SINGLETON_CLASS`
  2. 侧栏入口与单选样式：`SIDEBAR_CLASS`、`SIDEBAR_VIEW_MODEL_CLASS`、`SIDEBAR_ITEM_LAYOUT_CLASS`、`SIDEBAR_ITEM_STYLE_CLASS`
  3. 顶栏入口：`CAPTION_BUTTONS_CLASS`、`DEBUG_CAPTION_BUTTON_CLASS`
  4. 原生主题与顶栏高度：`SALT_THEME_CLASS`、`SALT_THEME_TEXT_STYLES_METHOD`、`BASIC_SCREEN_DEFAULTS_CLASS`
  5. 播放队列桥接：`PISCES_MEDIA_ITEM_CLASS`、`PLAYBACK_CONTROLLER_CLASS`、`PLAYBACK_MODE_CLASS`、`STATE_FLOW_CLASS`
  6. 宿主 Room 数据库与原生歌单：`APP_DATABASE_HOLDER_CLASS`、`TRACK_ENTITY_CLASS`、`PLAYLIST_REPO_CLASS`；同时核对 SQL 表结构、协程块及布尔参数语义

- `EmbeddedUiHooks.installState` 区分未启动、权限不足、Hook 失败和成功。只有宿主权限接口返回未授权时才提示授予权限；Hook 失败提示版本兼容问题并记录具体失败点，禁止将所有失败都归为权限问题。宿主在保存授权后启动插件，不做定时重试或自行写授权数据。
- SPW 1.20 队列项使用泛型包装，读取其 getter 时 JVM 返回类型为 `Object`，随后验证结果为 `PiscesMediaItem`；不要要求泛型 getter 返回具体媒体类型。文件夹移除接口的第二个布尔参数为 `protectPlaylistTracks`，使用 `true` 保留歌单曲目，该接口不删除磁盘音频文件。

### 5.2 UI 视觉与路由互操作规范

- **主题与尺寸原生复用**：
  - 暗黑模式运行时优先通过 `rememberHostSaltColors()` 读取宿主 `SaltTheme.getColors(Composer, int)` 及具名颜色 getter，兜底色板与 Markdown 代码块底色一律保持中性炭灰，**禁止引入蓝灰偏色**；
  - 侧栏选中/悬停底色通过 `rememberHostSidebarBgColors()` 读取 `LocalSidebarItemStyle` 的精确 64-bit `Color`（读取期间临时置位 `EmbeddedUiHooks.bypassSidebarStyleMask = true`）；
  - 字体使用宿主 `SaltTheme.getTextStyles(Composer, int)` 的 `getMain()`，不得按返回类型任选正文样式；顶部安全边距与标题栏高度通过 `rememberHostScreenHeaderMetrics()` 实时读取 `BasicScreenDefaults` 的两个具名 getter，禁止写死魔法 `top` 间距。
- **第三方插件共存与单选互斥**：
  - 主页面叠加在 `AppNavigation`（`priority = 100`，位于默认 `50` 的三方插件之下）；
  - `Navigator`（`navigate` / `replace` / `back` / `forward`）Hook 使用 `priority = 200`（高于 `SPW-Listen-Stats` 的 `100`），自发同路由协商时通过 `isSelfNavigationDispatching = true` 避免误关闭自身；
  - SPW 禁止对 `@Composable` 使用 `hookMethod`，侧栏单选互斥通过 Hook 非 Composable 的 `SidebarItemStyle` 四个方法 + `nudgeHostNavBackStack()` 触发重绘实现。侧栏 Composable 存在多个同名重载，入口 Hook 须提供完整逻辑参数类型。
  - Aura 侧栏入口位于“设置”正上方：仅替换侧栏列表中 `SidebarRouteItem` 的调用位置，按实际 `Settings` 路由类型识别，在同一列表项内纵向排列 Aura 与原生设置项；原项继续调用宿主公开合成入口渲染。不要按固定索引、文案或屏幕坐标定位，不再追加到列表末尾或按底部间距悬浮；侧栏 Hook 失败时记录并使用现有顶栏入口。新增入口/路由 getter 与实际调用位置均纳入宿主契约。
- **事件防穿透**：聊天页与独立设置弹层在内容之前放置 `HostInputShield` 背景兄弟节点，接收空白处的点击、拖动和滚轮事件；前景控件按正常命中路径处理输入。禁止在公共祖先的 `PointerEventPass.Final` 无条件消费事件，这会将鼠标轻微移动误判为子控件手势取消，造成按钮需要重复点击、拖动异常。
- **聊天视觉层级**：消息区与输入区的共同父容器只承担布局、测量和菜单定位，不添加整块卡片背景、描边或圆角裁剪。普通助手回复直接融入页面，以发送者、留白和阅读宽度区分；卡片用于歌单、待确认操作、折叠内容及输入等有实际分组或交互用途的区域，错误/系统通知保留语义区分。不要通过全局透明化 `assistantBubbleBg` 实现，Markdown 表格等仍使用该色值。
- **过程展示**：思考/操作过程使用默认收起的轻量文字入口与就近箭头，不加整条背景、描边或字符计数；用时仍复用原推理时段计算，缺少时长时显示“处理过程”，不伪造整轮耗时。展开后过程文字正常排版，实际工具调用用中性图标、操作摘要和状态行区分；不从模型正文猜测工具，也不展示不存在的命令执行。`ConversationEvents.onActivity` 沿三种协议的同步工具调用链传递，注册表和定时命令不持有请求观察者；三种协议 Runner 在允许工具的轮次暂存尚未分类的普通文本，轮次结束后将工具前说明直接作为纯文本 activity 发送，确定无工具时才提交最终正文；不能先发布正文再撤回。明确不带工具的最终汇总/兼容路径继续流式。`StreamingReplyBuffer` 保留文字与工具先后关系，任何 activity 都不清空正文；仍按 45ms 合并已确认的文字增量，工具边界即时刷新。过程摘要随会话保存，旧历史按原 reasoning 展示；取消/重启后的未完成操作显示结果待核实，摘要不携带参数、原始工具返回或执行权限。
- **音乐视觉资源**：通过宿主公开 `WorkshopApi.library.getCoverById` 按曲目 ID 获取封面，不自行解析音频、拼缓存路径或引入图片依赖。`EmbeddedMusicArtwork` 共用可注入加载器，在 IO 线程串行加载/解码并保存最多 32 张 192px 缩略图，包含无封面的缓存；页面重新打开、授权状态变化、封面操作结束或延迟任务完成时重建，不落盘。封面写入的确认图片来自冻结的 256px 缩略图，保持原比例，不走音乐缩略图的居中裁剪。歌单按不同专辑去重后，以候选曲目 ID 列表为种子稳定随机抽取最多 8 个候选，找到首张可用封面即停止加载并以单张显示；同一歌单重绘或重新挂载时保持选择，缺失时中性占位；封面色只作低透明度点缀，文字和操作继续使用宿主主题。欢迎页仅在可见、无对话且有权限时每 2 秒读当前曲目元数据，不重新扫描曲库。Skia 解码复用宿主运行时，直接调用已纳入 ABI 门禁。
- **播放队列载入**：`SpwPlaybackQueueBridge.playTracks()` 必须严格遵循 SPW 原生三步起播序列：`setPlaybackQueue(list, safeIndex)` → `prepare()` → `play()`，确保切换歌单后立即起播而非停在暂停态；读取 `StateFlow.value` 时必须通过公开接口 `kotlinx.coroutines.flow.StateFlow.getValue()` 反射调用。

- **对话阅读宽度**：普通正文、发送者、过程区、待确认操作与消息操作栏共用居中的 840dp 阅读列；歌单和正文中的 Markdown 表格/代码块可扩展到 1024dp。正文按 Markdown 块单独限宽，不按整条消息是否含歌单决定文字宽度；窄窗口按可用空间收缩，不设最小阅读宽度。尺寸复用现有消息组件中的两个常量，页面继续使用既有居中容器，思考占位行与正文对齐，不另建布局框架。
- **动效**：共用 `AiTheme` 中的 `auraTween`、`auraVisibilityState` 与内容淡入修饰符，快速克制；欢迎/对话与会话切换只淡入当前内容，流式增量不重新淡入，也不保留可交互的旧会话。输入框以底部为锚点在 140ms 内伸缩；发送/停止共用同一主点击节点，状态立即更新，回复中有草稿仍保留停止与排队。菜单触发背景和箭头对应展开态。宿主偏好 `ui.reduce_motion` 统一关闭插件自身动效；中断中的展开也须收敛，不通过条件替换可见内容导致草稿或焦点重建。不增加独立动画配置源、弹簧或工作流框架。
- **用户手册**：顶栏“历史”左侧入口，打开系统浏览器阅读随插件分发的离线 HTML；src/main/resources/manual.html 是唯一正文、样式和脚本，不再维护 Compose/Markdown 副本或运行时转换器。EmbeddedUserManual 只将资源导出到用户数据目录 manual/index.html 并打开本地 URI，IO 在现有串行后台执行器执行，失败须可见；不读取配置/凭据、不启动服务、不引入网页运行时。页面使用顶部细导航、居中阅读列和右侧页面目录；窄屏改为横向目录。正文按开始使用、AI 能做什么、聊天与操作确认、模型接入、外部智能体、常见问题与数据六章组织，能力章覆盖实际工具与示例，场景限制就近说明、确认规则集中维护；不提供页面搜索框，保留文本选中复制与代码复制；顶栏使用“更新日志”链接（项目 Releases）、带日/月图标及滑动过渡的小型主题开关与右侧 GitHub 仓库图标，开关两侧以细竖线分隔。SVG 内联，无新增图标依赖，prefers-reduced-motion 关闭过渡。不添加宣传导语、大按钮组或侧栏说明；页面不自动加载外部资源，外部链接仅由用户点击导航。复制接口不可用时保留选择并提示 Ctrl+C。内容不进入模型上下文或用户配置，能力变化时同步维护，不写死实时端口/额度承诺。

### 5.3 SaltUI（`Moriafly/SaltUI`）关系与 UI 改造边界

- **宿主 UI 框架事实**：SPW 本身基于 Moriafly 开源的 [SaltUI](https://github.com/Moriafly/SaltUI)（包名 `com.moriafly.salt.ui`，Maven 坐标 `io.github.moriafly:salt-ui`）构建；`SpwHostSymbols.kt` 中的 `SaltTheme`、`SaltColors`、`SaltTextStyles`、`BasicScreenDefaults` 均来自 SaltUI。
- **改插件内部 UI（无需反编译 SPW）**：
  - 核对 SPW 原生配色语义、圆角、间距、弹窗、开关、分组卡片等视觉与交互规范时，**直接查阅 SaltUI 开源源码**，无需反编译 SPW 猜测实现；
  - 常规修改 Aura 自身页面布局与组件时，直接基于 `AiTheme.kt`（`SpwPalette`）和基础 Compose 组件开发即可；
  - SPW 1.20 的 `SaltTheme`、`SaltColors`、`SaltTextStyles`、`BasicScreenDefaults` 已保留原名，当前桥接按真实签名读取，无需新增依赖。未来直接复用 SaltUI 组件前须核对宿主提供的类与 ABI，遵守 `compileOnly` 宿主依赖约束，避免独立打包同名运行时类；旧版本混淆情况不能直接套用到新版。
- **宿主联动与跨版本升级（仍需核对混淆符号）**：
  - 侧栏/顶栏/路由及数据桥接仍依赖 `SpwHostSymbols.kt` 中的混淆类名；SPW 升级时可对照 SaltUI 源码、Compose 调试语义、方法签名及调用关系辅助定位。字段顺序与相同类型签名不能单独证明业务语义，映射需经过校验和实机确认。

---

## 6. 配置与本地存储规范（单一数据源）

为彻底消除早期双写配置导致的覆盖风险，当前严格划分职责：

| 数据源 | 位置 | 唯一职责 | 读写规则 |
| --- | --- | --- | --- |
| **API 预设** | `~/.spw-ai-assistant/presets.json` | 多组 API 预设的 `providerId / baseUrl / apiKey / model / systemPrompt` 及 `activePresetId` | **唯一数据源**，由 `LocalDataStore` 维护，至少保留 1 组；仅首次无此文件时调用 `PluginConfig.loadLegacySeed()` 种子初始化 |
| **SPW 宿主偏好** | SPW 插件目录 `config.json` | 仅管理 `preference_config.json` 暴露的 4 个偏好：`ui.show_sidebar_entry`、`ui.reduce_motion`、`playback.auto_list_loop`、`playlist.default_count` | 由 `PluginConfig.loadHostPreferences()` / `readHostPreferences()` 读写并缓存在 `EmbeddedUiController.hostPreferences`；**禁止**反向同步覆盖 `presets.json` |
| **ChatGPT OAuth 凭据** | `~/.spw-ai-assistant/chatgpt_auth.json` | 持久化 `extAgentHostId` (`urn:uuid:...`)、已验证签发的 `clientId` (`oaiapp_...`)、轮换令牌与账号信息 | 复用 `VersionedJsonDocument`；**仅在 `oauth/token` 换令牌成功后落盘 `clientId`** |
| **对话与歌单卡片历史** | `~/.spw-ai-assistant/chat_history.json` | `llmHistory`（上限 20 条纯文本）与 `displayMessages`（上限 80 条，含持久化歌单卡片） | `VersionedJsonDocument` 保护写入，故障降级但保留原件 |

### 持久化、恢复与向后兼容

- 文件端口为可注入 `JsonFileAccess`，版本与保护策略由 `VersionedJsonDocument` 统一维护；`LocalDataStore` 的静态 IO 方法保留为兼容入口。默认目录仍为 `~/.spw-ai-assistant/`。
- 区分 Missing、Loaded、Corrupt、IoFailure、UnsupportedVersion。只有 Missing 才能初始化；损坏、无法读取或较新 schema 时保留原件、展示警告，并禁止默认值写回覆盖。首次初始化在同一路径锁内再核实缺失，避免两个初始化器互相覆盖。
- 初始化直接返回已创建或并发出现的文档，不递归重载，也不在同一路径锁内重复读取；普通保存仍重新读取，防止覆盖外部损坏或较新版本。所有会话保存（包括清空）统一经控制器私有 FIFO 入口，失败显示警告并保留内存与原文件，后续成功保存清除该警告。
- 写入使用唯一临时文件与原子替换，仅在 `AtomicMoveNotSupportedException` 时退回普通替换；权限/磁盘错误向调用方报告，失败的中间文件留供恢复。这里保证的是进程内串行和文件替换语义，不是跨进程事务或断电持久性。
- schema：预设 v1、对话历史 v2（兼容 v1）、OAuth v1。对话的可选 `activities` 仅存过程文字与工具摘要/状态，默认空列表；恢复时 RUNNING 转为 UNKNOWN，不重放工具。新增字段必须带默认值；不得覆盖不认识的较新版本。OAuth 轮换凭据落盘失败要可见，同时保留内存中刚签发的令牌，避免丢失单次轮换结果。
- 历史可保存提案展示元数据与终态，不保存执行闭包/授权能力。重启后 PENDING 显示 EXPIRED，EXECUTING 显示 UNKNOWN；同进程切会话可从服务恢复当前状态。清空历史写合法空文档，不以删除文件实现。
- `bridge.json` 停止时写 `running=false / port=0 / token=""`，撤销发现信息；保持原有回环绑定、Host/Origin 与 Bearer 检查。

---

## 7. 线程、请求生命周期与滚动

| 线程 | 用途 | 关闭规则 |
| --- | --- | --- |
| UI / 组合线程 | Compose 与内存交互；禁止同步磁盘、网络和宿主写操作 | 后台更新通过 `updateUiState` / Snapshot 提交 |
| `spw-ai-embedded-worker` | 协调器串行执行对话与 Tool Loop | 取消请求，完成等待方，丢弃迟到结果，再中断 worker |
| `spw-ai-request-deadline` | UI/Bridge 请求超时，包括尚未开始执行的请求 | 协调器关闭时停止 |
| `spw-ai-request-cleanup` | 取消后的连接释放；不能阻塞逻辑取消或等待方完成 | 接收的清理任务继续执行，关闭后不再接收 |
| `spw-ai-tool-timer` / `spw-ai-timer-worker` | 单线程计时、两线程执行已准备业务工具；宿主写操作仍串行 | 取消等待任务后 shutdown；不打断已开始的调用 |
| `spw-ai-embedded-io` | 初始读盘、配置和历史 FIFO 读写 | `shutdown()` 排空已接收写入，不用 `shutdownNow()` 丢弃保存；等待超时记日志 |
| `spw-ai-embedded-aux` | 预加载、模型测试、OAuth、宿主写操作 | 关闭时中断可取消任务；已发生的宿主变更无法据此撤销 |

- 所有后台 Compose 状态更新必须通过 Snapshot；控制器锁保护表现状态，协调器锁保护请求和历史，均不允许主动等待网络/磁盘。
- 同时只有一个逻辑对话请求；UI 忙时沿用排队，Bridge 忙时拒绝。取消或超时必须立即完成等待方，即使任务仍排在执行器里。每个请求拥有独立取消信号与连接，停止聊天不能断开模型测试。
- 取消只能阻止后续逻辑提交；不承诺强杀不响应中断的第三方宿主调用。旧 worker 若不退出，新请求可能排队，但仍受自身 deadline 保护。
- `StreamingReplyBuffer` 保留 45ms 合并节流与首帧即时刷新，结束使用最终完整文本；协议层不得操纵 UI 状态。
- 列表继续使用 `CompatLazyColumn` 和消息 key。FollowLatest / FreeRead 由用户滚轮、拖动与键盘意图控制；程序滚动、完成、错误和布局变化不把自由阅读强行拉回。返回底部或新问题可恢复跟随；按会话有界保存位置和模式，恢复识别不得依赖重新生成的 UI 消息 ID。
- 输入菜单放在消息区与输入区的共同父容器内，使用按钮和容器的实测根坐标定位；先按锚点上下可用空间约束高度，再放置，超长内容使用菜单已有滚动。模型、思考强度、快捷指令共用一个弹层，避免切换时旧菜单退场仍挡住点击。菜单外关闭由公共祖先仅在 `Initial` 阶段按下且位于菜单/触发按钮之外时消费；不能消费菜单内或触发按钮的按下，也不能无条件消费移动事件。外部点击不穿透，触发按钮可一次切换或关闭；保留方向键、Esc、焦点返回和输入法组合态。定位与关闭逻辑留在 `EmbeddedOverlay.kt`；阅读状态留在 `EmbeddedAiScreen.kt`，不写死按钮坐标。

---

## 8. 业务服务与协议规范

### 8.1 LLM 客户端（`OpenAiClient` / `OpenAiResponsesSupport` / `AuraToolRegistry`）

- **协议策略**（保留各 Runner，新增协议按同一边界扩展）：
  - 常规 OpenAI 兼容服务商：走 `POST /chat/completions`（`stream=true`，最多 6 轮 Tool Calling，不支持工具时自动降级为 `runFallbackMode` + `[TRACKS:]`）；
  - `ApiProvider.CHATGPT_SUBSCRIPTION`：走 OpenAI **Responses API**（`POST https://api.openai.com/v1/responses`，必须设置 `"store": false`、`stream: true`，使用扁平化 `tools` schema 与 `function_call` / `function_call_output` 无状态多轮回传），遇到 `401` 自动强制刷新 OAuth Token 并重试一次。
- **模型列表兼容**：`parseModelIds()` 同时兼容标准 `data[].id`、SIWC `models[].slug`（自动过滤 `visibility == "list"`）与 Ollama `models[].name`。
- 专辑/成组歌曲播放复用 `propose_playlist`：`play_now` 默认 false；明确播放时传 true，可用 `start_index` 指定所选列表的 0-based 起播位置，一次产出卡片并经 `AuraHostActions.playTracks` 起播，不另建原生歌单。启用播放即为宿主写操作，进入既有串行通道；普通提案保持只读，延迟调用沿用同一准备规则。聊天使用请求中的自动列表循环偏好，Bridge 直调从控制器取得当前偏好，均不在服务层读取配置文件。播放失败保留卡片和结果未知语义，不自动重试。`search_tracks.album` 精确筛选并按已有音轨编号排序，未知编号置后、相同编号保持原顺序；不猜测未提供的碟号或缺失曲目。
- 工具 schema 集中在 `AuraToolSchemas`，`AuraToolRegistry` 负责分发和提案，`AuraFolderTools` 负责目录领域；具体分页/返回上限按各工具契约，提示词禁止编造真实曲目、编号和宿主 ID。
- 文件标签领域由 `AuraMetadataTools` 持有字段定义、补丁校验、预览及批量结果，`SpwMetadataBridge` 复用宿主 JAudioTagger，不新增依赖、不写数据库冒充文件修改。`get_track_metadata` 读实际文件，保留多值；`edit_track_metadata` 每次最多 20 首，`edits` 逐首指定字符串字段，缺省不变、空字符串清空、null 拒绝。全部写入须按原 ID 确认，冻结字段、ID/路径、原标签及文件大小/修改时间/文件标识；确认和到期时复核，提交前桥接再次复核。写入进入同一串行边界，逐文件重新读取核实，失败停止后续文件；已调用文件仍尝试重读入库，刷新失败与写入未知分开报告，不跨文件回滚、不自动重试。`edit_track_metadata` 仅开放本地 FLAC、MP3、M4A/MP4、OGG Vorbis，文字编辑不改封面、不处理远程或 CUE 虚拟音轨；封面走下述独立领域工具；不承诺绕过外部进程竞争或断电保护。ID3 保留总数清空序号时的 0 占位按未设置处理，读取仍如实返回原值。标签类、接口、字段键全部集中在符号表并纳入 ABI 契约；定时器不新增专属分支。
- 六项维护能力沿既有 `AuraToolPreparation → PreparedToolCall → HostActionService/ToolTimer → SerializedHostActions` 进入。`AuraLibraryMaintenance` 管理移库、物理文件整理与只读体检；`AuraPlaylistTransfer` 管理导入/合并/去重；`AuraCoverTools` 管理图片来源、冻结预览及批量写后刷新。只拆有业务规则的领域，文件 IO 保留一个可注入 `TrackFileAccess`，宿主数据库/原生操作保留一个 `SpwLibraryMaintenanceBridge`；不建立通用任务图、文件迁移策略注册表或新执行器。
- `remove_library_tracks` 最多 100 首，仅调用经过实际字节码核对的原生删除协程并等待完成，不调用文件删除；false 表示不保护歌单绑定曲目，预览明确关联影响。`trash_track_files` 和 `organize_track_files` 同样每批最多 100，拒绝当前队列占用、共享文件及符号链接/联接。冻结文件属性，逐首复核；仅同盘移动、父目录已存在、不覆盖、不改变扩展名。回收使用可注入文件端口中的系统 `MOVE_TO_TRASH`，失败无永久删除回退；开发测试不得真实回收用户文件。物理动作与宿主索引不是一个跨系统事务，部分失败停止、已变更不自动回滚、UNKNOWN 不重试。
- `SpwLibraryMaintenanceBridge.relocate` 在宿主 Room `DBUtil.performSuspending` 写事务中条件更新 Track.path，以既有 Vri 转换生成宿主路径，保留主键及关联。SQL 表结构要按目标宿主核对；读后验证精确 ID/路径。原 `TRACK_REPO_UPDATE_TRACKS_METHOD` 实际是删除事务，已经移除，不能恢复或仅凭同签名猜语义。收藏改为本地 Track/SyncTrack 条件更新并重读，云同步 mergeStateData/冲突规则尚未实机验收，不承诺跨设备收藏同步。
- `audit_library` 只读，每页 200/最多 500，区分 missing/unreadable/host_unreadable/unsupported；默认元数据相同只是候选，完整文件 SHA-256 相同是文件级证据，不代表跨编码音乐指纹。只比较同页；跨页须指定候选一起复核。延迟检查绑定安排时范围，不扩成到期全库；不自动清理。
- `manage_playlist_content` 只解释本地 M3U/M3U8/PLS 完整路径（UTF-8/GB18030，最多 2 MiB/500 条），不按文件名猜，不下载音频。未匹配列明，显式 skip_unmatched 才准备变更；合并最多 20 源歌单，范围最多 2000。冻结源文件及源/目标成员、身份和哈希；原生不可用条目不静默跳过。去重默认按路径，可选完整文件哈希；同 ID 无法只移除某次条目则拒绝。变更后重读成员及计数，不把宿主 skipped/部分写入报告为成功。保留源歌单和音频。
- `track_cover` 复用 `search_metadata_candidates.artwork_url`，本地 JPEG/PNG 或受支持的 iTunes/网易云 HTTPS 图片域，拒绝重定向；最多 10 MiB/4096 边长/1600 万像素。preview 是不可执行展示卡片，write 每批 1–20 首，冻结图片字节及歌曲原标签/封面/文件属性，确认不重新下载；替换全部内嵌图片为一张，文字标签保留，写后验证图片哈希及文字。使用宿主 JAudioTagger，不新增依赖；ImageIO 使用内存输入，图片解码在后台。已尝试文件（包括失败项）仍尝试宿主重读，失败停止后续；缓存刷新与文件结果分别报告。
- 新增维护卡片沿 PendingHostAction.reviewDetails/coverPreview 展示，默认折叠、详情按内容自适应且最高 340dp、超出后内部滚动、文字可复制；执行前后保留原范围与结果。历史与 Bridge 只保存展示数据，不恢复参数执行权；timer 到期结果同样返回原冻结卡片的终态，不重复登记新操作。
- `get_metadata_genres` 经宿主端口读取实际 `GenreCatalog.values/getTags`，首个 tag 为规范写入值，其余为宿主别名；无 tag 的 Others 不作为可写值。不在插件硬编码第二份目录。显式修改 genre 时按原生别名/大小写规范化、多值逐项校验；目录外标签拒绝，不自动映射到 Pop/Others，不根据语言猜曲风。仅修改其他字段时不清洗原曲风。结构化 `metadataPreview` 与可选 `metadataResult` 只供展示，保存时不带参数或能力；旧历史兼容为空。执行前后复用同一张默认收起的卡片与冻结预览，收起只显示短摘要，展开逐首展示原值/新值及 VERIFIED/FAILED/UNKNOWN/NOT_EXECUTED 结果；曲库刷新异常单列，不按整批状态推断逐首结果或解析日志反推状态。成功状态不再展示原始逐行结果日志，旧记录同样适用；失败/待核实的诊断仍保留。逐首成功只显示简短状态。元数据详情、维护详情与歌单曲目列表共用 ChatTrackListMaxHeight（340dp）上限；展开时按实际内容自适应高度，只有超出上限才内部滚动，不按歌曲数量估算高度，也不为空内容预留整块固定空间；路径按需展示、正文可复制，确认/取消与歌单操作保持独立可用。
- `MetadataSourceClient` 是可注入的独立只读源查询边界，根注册表与快照注册表共享实例；当前查询 iTunes/网易云，不新增依赖、后台执行器或自动写入。一次绑定一首真实曲目，timer 仍走通用准备逻辑。返回来源/源内 ID、原生兼容字段及标题/艺术家/专辑匹配证据和时长差；保留版本差异，不推断专辑艺术家或混拼不同候选。网络错误、空结果、格式异常分别处理并保留部分源结果；请求限时、响应限量，失败不自动重试。源代码改编自 GPL-3.0-only 上游，固定提交与归属见 `THIRD_PARTY_NOTICES.md`；组合分发附 GPL 全文、原 Apache 许可、修改说明及本版本完整对应源码。
- Chat Completions、Responses、Anthropic 的工具参数解析失败必须返回对应调用 ID 的工具错误，禁止补成空对象后执行。Bridge 缺省 arguments 可表示空对象，显式提供的 arguments 必须是对象；依赖曲库的工具初始化失败返回 503，不继续执行。`timer` 查询、取消及纯播控不初始化曲库；安排依赖曲库的目标时由准备入口加载，失败不安排。Responses 工具显式 `strict=false`，保留可选字段及 timer 的开放目标 arguments。扫描失败不可报告成功；宿主成功而缓存刷新失败时明确提示旧缓存仍被保留，禁止伪报零首。
- 高风险提案使用 PENDING → EXECUTING → EXECUTED / FAILED / UNKNOWN，另有 CANCELLED / EXPIRED。同 ID 最多执行一次，重复确认返回已有状态/结果；执行中不可取消或重试。默认有效期 15 分钟、最多保留 128 项由 `HostActionPolicy` 注入，排队到实际执行前再次验证期限和目标。UNKNOWN 要先核实宿主状态，禁止自动重试。
- 宿主写端口的 `Result.failure` 不保证没有副作用，工具结果用 `outcomeUnknown` 保留这种不确定性，确认服务映射为 UNKNOWN；调用前可确定的参数/验证失败仍为 FAILED 或 EXPIRED。Bridge 对外提供 `outcome_unknown`。目前宿主端口没有事务提交证明，不能从异常类型推断已回滚。
- `/v1/tools/call` 中旧 `confirm=true` 不再授予执行权；确认使用 `/v1/actions/confirm` 的 `action_id`，取消使用对应 cancel 端点。CLI 人工审阅后用 `aura confirm <id>`；MCP 用通用 `aura_confirm_action` / `aura_cancel_action`。兼容保留的 CLI `--yes` 仅是当前调用内“预览→确认返回 ID”的一次性委派，不应用它重建已审阅的另一份预览。

- Chat Completions 达到工具轮次上限后保留工具定义并显式 tool_choice=none，附加只汇总真实结果/待确认/未处理的指令；工具回传保留该轮 reasoning_content。正文中出现已知 DSML 原始标记时，在既有传输支持内隔离分帧标记与其后内容，绝不从正文解析执行；无正式 tool_calls 的自动工具轮次仅允许整轮一次格式纠正，已完成调用的历史不重放，再失败明确提示未执行。最终汇总与兼容路径保留普通文字流式，并对被隔离调用追加可读提示，不撤回已发布文字。不能用隐藏正文替代协议收尾约束，也不引入通用 XML 执行器、无限重试或新协议框架。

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
- **日志与失败可观测性**：统一使用 `AuraLog`（`[Aura]` 前缀）；宿主 Hook 安装或反射读取失败时必须通过 `AuraLog.warn` / `AuraLog.warnOnce` 输出诊断信息，禁止完全静默吞掉异常，同时禁止打印任何 API Key、OAuth Token 或隐私内容。文件读取只将 IO/权限故障降级为不可读，JSON 解析只捕获格式异常；意外程序错误应传播。新增故障边界仅记录脱敏的异常类型，不能直接打印可能携带文件内容或凭据的异常消息。
- **安全**：API Key 与 OAuth Token 仅本地明文保存于 `~/.spw-ai-assistant/`，**严禁**写入日志、异常消息、对话记录或 GitHub 源码包；Key 输入框必须默认遮掩（`PasswordVisualTransformation`）。

---

## 10. 常见扩展 Checklist

### 10.1 新增模型厂商
1. 在 `PluginConfig.kt` 的 `ApiProvider` 枚举中新增项（定义 `id`、`displayName`、`defaultBaseUrl`、`defaultModel`、`requiresApiKey`、`shortPresetName`，`CUSTOM` 保持在最后）。
2. 在 `OpenAiClientTest` / `ChatGptAuthServiceTest` 补充 `effectiveBaseUrl()` / `requiresApiKey()` 断言。
3. 同步更新 `README.md`。

### 10.2 新增本地曲库 LLM 工具
1. 在 `LibraryService` 实现业务方法（返回中文纯文本并限制条数上限）。
2. 在 `AuraToolSchemas` 声明 schema（注册表保留委托入口），并在 `executeTool()` 中解析参数、回调 `onStatus` 与调用服务方法（Responses API 会自动经 `convertToolsToResponsesFormat()` 转换）。
3. 视需要更新 `buildSystemPrompt()`，并在 `AuraToolRegistryTest` 补充单元测试。

### 10.3 新增设置页配置项 / 按钮
“关于 Aura”独立分组包含检查更新与意见反馈；更新日志继续链接项目 Releases，意见反馈链接项目 Issues。
1. 偏好开关/滑块：在 `preference_config.json` 声明 → 在 `PluginConfig` 添加 `KEY_*` 与 `HostPreferences` 字段及读写逻辑 → 在 `AiAssistantPlugin.configListener` 中同步到 `EmbeddedUiController`。
2. 静态回调按钮：在 `AiAssistantPlugin.companion` 添加 `@JvmStatic @JvmName("xxx")`，**切勿修改已有方法的全限定名**（`preference_config.json` 通过反射调用）。

### 10.4 适配新版本 SPW
1. 使用 JDK `ClassFile` / `javap` 核对新版本 SPW 归档中 `SpwHostSymbols.kt` 的所有混淆类/方法/字段名并更新。
2. 执行 `.\gradlew.bat test plugin` 并运行 `.\scripts\verify-abi.ps1 -RequireHost -SpwHostArchive <实际宿主归档>`，确认 `TOTAL MISSING: 0`、`TOTAL FORBIDDEN JRE CALLS: 0` 与 `TOTAL HOST SYMBOL FAILURES: 0`。
3. 实机验证浅/深色背景无缝对齐、顶部标题高度对齐、侧栏单选互斥、三方插件切换与歌单起播。

---

## 11. 版本发布与干净源码包规范

- **单一版本号源**：只需修改 `build.gradle.kts` 顶部的 `val pluginVersion = "x.y.z"`（必须为标准三段式 SemVer，满足 PF4J 校验）：
  - `version` 与 `spmod { PluginVersion }` 自动复用该常量；
  - `generateBuildInfo` 任务自动生成 `BuildInfo.VERSION` / `BuildInfo.USER_AGENT`（供 `AiAssistantPlugin` 与 `ChatGptAuthService` 使用）；
  - `processResources` 自动将 `preference_config.json` 中的 `__PLUGIN_VERSION__` 替换为当前版本号。
- Rust CLI/MCP 的对外版本也由 build.rs 读取同一 Gradle 常量；Cargo 的私有 crate 版本不作发布版本，无需随插件手工双写。
- 同步更新 `CHANGELOG.md`。
- GitHub 标签发布通过 `scripts/extract-release-notes.ps1` 提取 `CHANGELOG.md` 对应版本正文；标签必须与 `pluginVersion` 一致，缺少更新日志时停止发布，不再自动生成 Release 说明。
- 执行 `.\scripts\package-clean-source.ps1` 自动生成干净 GitHub 源码包（自动排除 `build/`、`.gradle/`、`.idea/`、`.git/`、`.kotlin/`、`out/`、`logs/`、`*.spmod`、`*.log`、`*.hprof`、`*.zip`、`config.json`、`presets.json`、`chat_history.json`、`export_history.json`、`chatgpt_auth.json`、`local.properties`，并强制扫描确保 `0` 处 API Key 泄露）。

## 12. 验证与后续迁移边界

- 2026-12-04 发布前再次核对本机 SPW 1.20.0：当前宿主归档 SHA-256 为 `B84D89E497AD379BDB4649B789CF384CED44CD3253CC69815239150F388FD9AC`，与此前 `338ABAD0...` 归档不同。集中符号表已按当前归档重新定位页面、侧栏、主题背景、播放模式、歌单及文件夹/扫描入口；当前验证记录以 `docs/RELEASE-VERIFICATION-1.4.0.md` 为准，历史验证不能证明另一份同版本号归档兼容。
- 2026-12-04 架构修正：200 项 JVM 测试、26 项 CLI/MCP 合同、208 项真实 SPW 1.20 宿主契约通过；missing/forbidden/host failure/skipped 全为 0。新增覆盖资源释放、主动过期、关闭竞态、完整跨会话结果、线程池拒绝与 HTTP 连接生命周期。已观察本机运行中的 Aura 并完成只读查询，候选新包未安装；详情与剩余债务见 `docs/ARCHITECTURE-HARDENING-2026-12-04.md`。
- JVM：`.\gradlew.bat test plugin`；Rust：`cargo fmt --manifest-path cli/Cargo.toml --check`、`cargo clippy --manifest-path cli/Cargo.toml --locked --all-targets -- -D warnings`、`cargo build --release --locked --manifest-path cli/Cargo.toml`；CLI 合同：`python -B -m unittest discover -s cli -p "test_*.py"`。发布构建先生成 Windows x64 客户端，再 `gradlew test plugin -PrequireNativeCli=true`，缺少原生客户端必须失败。
- UI 或宿主桥接修改必须完整 ABI 与宿主符号校验，确认 missing/forbidden/host symbol failures 都为 0；静态/字节码通过不代替同签名成员语义、Room 表结构与实机 UI 验收。公开 CI 无宿主包时如实标记未验证，本地发布门禁使用明确归档路径。
- 2026-12-04 已针对本机 Steam 1.20.0 更新映射、主题签名及队列泛型读取；Compose / Workshop API ABI 与 208 项集中宿主契约全部通过，失败/跳过均为 0。宿主授权先保存再启动，原插件将 Hook 失败误报为未授权，现已区分。版本兼容范围以本次精确宿主归档为准，旧版 1.19.3.0 未重新验证；完整证据与实机验收清单见 `docs/IMPLEMENTATION-2026-12-04.md` 最新适配章节。
- Rust 只承接独立 CLI/MCP，收益是原生单文件分发和取消/协议合同收敛，不宣称播放器或模型推理提速。仅直接依赖 clap 与 serde_json，Cargo.lock 锁定传递依赖；当前验证 Rust 1.100.1 / Windows x64 GNU，CI 使用同版本 GNU 构建但须由 CI 实际运行验收。main 负责参数与呈现，bridge 负责回环发现、固定 HTTP 传输与取消，mcp 负责 stdio 协商及动态工具转接；不重新实现曲库、权限、冻结确认或定时器。原 Python 只转发，禁止继续在其中增加第二套业务逻辑。
- MCP 单会话最多并发 4 个 Bridge 请求，查询可并行、宿主写入仍由原服务串行；读 stdin 的主线程继续处理 ping/按请求 ID 取消，工作线程有界；EOF 取消连接并退出。取消结束等待而非撤销宿主动作，出错不自动重试。协商仅返回已支持版本；封面作为 image 内容，原操作 ID 与审阅数据仍保留。CLI 与 MCP 每次请求重读发现文件，只连接 127.0.0.1，不走代理、重定向或 DNS，不打印 token 或原始损坏配置。发布/手册/动态引导统一使用原生 exe，开发构建未附带 exe 时返回明确 404。
- Markdown 只在 parseMarkdownBlocks 分块，文本渲染不重复解释围栏；行内标签沿宿主字体与字号，真实代码块等宽，不使用行内背景造成 Skia 基线重叠。带主题颜色的 remember 必须包含完整 palette，不能只用 isDark。界面常规背景/悬停优先已有 palette，不再按文件复制一套色值。
- 宿主插件、Compose、JAudioTagger 和 JVM 桥继续保留；查询/Markdown/哈希等计算迁移必须先有端到端测量。保留现有依赖方向与显式串行端口，不因文件行数拆小文件，不引入 JNI、Rust 常驻伴随进程或通用工作流。
- 干净源码打包脚本原地创建唯一 ZIP，排除 cli/target 等产物，不建立临时复制树、不覆盖旧包、不调用删除。发布须同时附对应源码、原有许可与 cli/RUNTIME-NOTICES.html，不能只发布 .spmod。
