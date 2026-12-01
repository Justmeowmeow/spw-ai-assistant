# 更新日志（Changelog）

本项目版本号遵循 [SemVer](https://semver.org/) 规范。

## [1.2.1] - 2026-12-01

### 品牌与视觉优化
- **正式更名为 Aura**：同步更新插件名称、侧边栏入口、页面标题、设置项文案、弹窗标题、内置 System Prompt、默认推荐歌单名以及 README / LICENSE；同时兼容平滑展示旧版历史对话中的发件人名称。
- **原生顶部间距与标题栏高度对齐**：运行时直接读取 SPW 宿主 `BasicScreenDefaults` 的顶部安全边距与 `56.dp` 标题栏高度，与「音乐库 / 文件夹 / 设置 / 统计」切换时标题垂直位置像素级对齐。
- **侧边栏选中色与设置图标精修**：
  - 直接读取 SPW 原生 `LocalSidebarItemStyle` 的 64-bit 选中/悬停色值，浅色/深色/壁纸模式下与原生侧边栏完全同色；
  - 重绘顶部设置入口为圆润六齿连续轮廓齿轮图标。
- **气泡圆角统一**：统一用户气泡与 AI 回复卡片圆角为 `12.dp`，整体视觉更协调。

### 代码结构重构
- 将原先体量较大的 Compose UI 代码按单一职责拆分为独立模块：
  - `AiTheme.kt`（主题色板、宿主样式/高度读取、通用控件）
  - `AiIcons.kt`（全矢量 Canvas 图标与 ABI 安全 `Path` 工厂）
  - `EmbeddedHostNavigation.kt`（SPW 路由联动与侧栏/顶栏入口）
  - `EmbeddedAiScreen.kt`（主页面壳层与输入栏）
  - `EmbeddedChatComponents.kt`（欢迎页快捷卡片、思考指示行、对话气泡）
  - `EmbeddedPlaylistCard.kt`（推荐歌单卡片与曲目点播列表）
  - `EmbeddedSettingsModal.kt` & `EmbeddedSettingsDialogs.kt`（预设表单、模型下拉选择与未保存确认弹窗）

## [1.2.0-beta.1] - 2026-12-01

- 全面迁移至 Salt Player for Windows 原生内嵌 Compose 界面，移除旧版独立 Swing 窗口与 M3U8 导出面板。
- 支持左侧栏 / 顶部标题栏入口实时切换、原生页面切换过渡动画、底层防穿透拦截，以及与 SPW-Listen-Stats / TagWorkbench 等第三方插件路由与单选高亮共存。
- 内置零依赖 Markdown 渲染器（支持自适应列宽表格）与推荐歌单卡片；改为点击「立即播放」后再替换 SPW 播放队列并立即起播，并新增「自动切换为列表循环」配置开关。
- 新增右上角直达插件配置页齿轮按钮、未保存修改二次确认与在线检查更新功能。

## [1.1.0] - 2026-11-30

- 新增多服务商预设、实时模型列表拉取、一键连接测试、SSE 流式输出、Tool Calling 与本地配置/对话持久化。
