# Aura · SPW AI 音乐助手

[![Release](https://img.shields.io/github/v/release/Justmeowmeow/spw-ai-assistant?include_prereleases&style=flat-square)](https://github.com/Justmeowmeow/spw-ai-assistant/releases)
[![License](https://img.shields.io/github/license/Justmeowmeow/spw-ai-assistant?style=flat-square)](LICENSE)

**Aura** 是一款基于 [spw-workshop-api](https://github.com/Moriafly/spw-workshop-api) 开发的 Salt Player for Windows AI 音乐助手插件。v1.4.0 使用 Workshop API `0.1.0-dev25`、Compose Multiplatform `1.13.0`，针对当前 SPW `1.20.0` 发行包适配，离线兼容门禁已通过，实机交互待验收；具体宿主归档与验证范围见[发布验证记录](docs/RELEASE-VERIFICATION-1.4.0.md)。原生内嵌于 Salt Player 界面中，支持自定义 OpenAI 兼容 API 与多组预设管理、SSE 流式对话与 Markdown（含表格）渲染，结合本地曲库进行音乐品味分析与智能选歌，并支持一键将推荐歌单载入 SPW 当前播放队列开播。

## 功能特性

- **原生内嵌 Compose 界面**：
  - 全面适配 Salt Player 4 种窗口样式（无 / 亚克力 / 云母 / 云母 Alt）× 浅色 / 深色共 8 种外观组合（含自定义壁纸材质），实时复用宿主 `SaltTheme.colors` 与字体；
  - 支持在插件设置中一键切换入口位置：**左侧栏入口（Aura）** 或 **顶部标题栏图标**（保存后实时自动切换，无需重启）；
  - 与「听歌统计（SPW-Listen-Stats）」、TagWorkbench 等第三方插件友好共存，支持路由联动与单选高亮互斥。
- **多厂商预设、Claude 原生协议、Sign in with ChatGPT 与快捷模型切换**：
  - 内置 **DeepSeek、OpenAI、ChatGPT 订阅（OAuth，使用订阅额度免 API Key）、Claude（Anthropic 原生协议）、Gemini（Google）、SiliconFlow（硅基流动）、通义千问（阿里云百炼）、智谱 AI（BigModel）、Moonshot（Kimi）、OpenRouter、本地 Ollama（免 Key）** 以及 **自定义兼容端点**；
  - 支持 OpenAI 官方 **Sign in with ChatGPT（SIWC）** 开源本地应用 OAuth 2.0 + PKCE 授权，直接使用 ChatGPT Plus / Pro 订阅额度调用 Responses API（自动刷新轮换令牌）；
  - 输入框左下角提供 Antigravity 风格快捷模型选择器，支持已配置预设一键切换；在「模型与预设管理」中自动拉取模型列表、一键测试连接。
- **SSE 流式对话、思考强度切换、`/` 快捷指令与多会话历史**：
  - 支持实时流式输出、随时停止、用户消息 **「编辑并重发」** 以及最新回复 **「重新生成」**；
  - 自动捕获推理模型（DeepSeek / OpenAI Responses / Claude Thinking）的思考过程并默认折叠展示，输入框左下角支持快捷切换 **「思考强度（默认 / 关闭 / 低 / 中 / 高）」**（按预设独立保存）；
  - 输入框支持 **`/` 快捷指令面板**（`/当前`、`/队列`、`/续写`、`/宝藏`、`/品味`、`/歌单`、`/新对话`），支持中文/拼音/英文实时过滤与键盘上下回车直达；
  - 顶部支持 **「历史」** 多会话搜索、行内重命名、一键切换与 **「新对话」**，自动持久化并无缝迁移旧版单会话记录；
  - 工具轮次上限后显式停止工具调用并汇总已完成、待确认与未处理部分；隔离服务返回的原始 DSML 标记，最多一次格式纠正，仍异常时明确提示这些调用未执行，保留已生成卡片。
  - 内置零依赖 Markdown 渲染器（含自适应列宽表格）与一键复制回复。
  - 顶栏「用户手册」用系统浏览器打开离线 HTML，按开始使用、AI 能做什么、聊天与操作确认、模型接入、外部智能体、常见问题与数据六章组织，集中说明全部现有工具能力、自然语言示例及实际限制，采用顶部细导航、居中正文与右侧目录，顶栏包含更新日志、带动效的主题开关及 GitHub 入口，移除手册搜索框，保留正文选中复制和代码复制；宿主 Aura 偏好可统一开启「减少动效」。
- **本地曲库、播控与音乐管理**：
  - 新增六项管理能力：`remove_library_tracks` 单首/批量移出曲库并保留文件；`trash_track_files` 将选定音频送入系统回收站；`audit_library` 只读列出失效与疑似重复候选；`organize_track_files` 同盘移动、重命名；`manage_playlist_content` 导入 M3U/M3U8/PLS、合并原生歌单或去重；`track_cover` 预览/写入封面，在线查询仍复用 `search_metadata_candidates`。
  - 六项复用既有工具准备、确认 ID、串行宿主端口和通用 timer；变更前默认收起卡片，展开查看逐首路径或图片，执行后保留同一份预览与结果。只读体检、封面预览不会修改数据；确认前后目标变化拒绝，部分失败停止、结果未知不重试。
  - 文件变更每批最多 100 首，回收/移动前需移出当前队列；同盘整理要求目标目录已存在、不覆盖、不改扩展名，不处理 CUE 共享文件、符号链接或附属歌词/封面。移库可能使歌单出现不可用项，重新扫描可能再次入库；成功移动保留 Track ID 及歌单/收藏/听歌关联。
  - 体检每页默认 200、最多 500 首，重复比较仅限本页；默认元数据相同只是候选，可进一步比较完整文件 SHA-256。哈希不能识别不同编码的同一首音乐，跨页候选需指定一起复核，不自动清理。
  - 歌单导入每批最多 500 路径/2 MiB，支持 UTF-8、GB18030，相对路径以歌单目录为基准；只匹配已入库的完整路径，未匹配需显式选择跳过。合并最多 20 源歌单、处理范围最多 2000 首；原生歌单有不可用条目时拒绝静默遗漏，成员及数量写后核验。仅改变目标歌单，不删除音频或源歌单。
  - 封面每批 1–20 首，支持本地 JPEG/PNG 或查询返回的 iTunes/网易云 HTTPS 图片，最大 10 MiB/4096 边长/1600 万像素；确认使用冻结图片，替换全部内嵌图片为一张新封面，文字及自定义标签保留。四类合成音频通过写后验证，真实宿主缓存刷新、窗口交互及回收站操作仍待验收。
  - 向 AI 暴露 `get_library_summary`、`get_current_playing`、`get_playback_queue`、`get_listening_stats`、`search_tracks`、`sample_tracks`、`propose_playlist` 七个本地工具，基于真实曲库、当前待播队列与播放/入库记录进行分析、续写队列、重温久未听过的收藏宝藏歌与智能选歌；
  - 同时支持播放、音量、倍速、循环模式、队列编辑、原生歌单管理、收藏、曲库文件夹管理及扫描；
  - `get_track_metadata` / `edit_track_metadata` 读取和编辑真实文件标签：标题、艺术家、专辑、专辑艺术家、曲风、年份、音轨号/总数、碟号/总数与备注；每次最多 20 首，可逐首设置不同字段。执行前后复用默认折叠的卡片，展开按歌曲展示“原值 → 新值”和逐首执行结果，收起仅显示短摘要，成功日志不重复铺开；歌单与元数据曲目列表按内容自适应高度，最高 340dp，超出后内部滚动；确认原预览 ID 后写入并刷新曲库；未提供字段及封面保留。`get_metadata_genres` 读取 SPW 原生流派目录，服务端拒绝目录外的曲风，支持原生别名规范化和多值。`search_metadata_candidates` 查询 iTunes/网易云候选，保留来源、源内 ID、匹配差异与缺失字段；仅查询，不自动写入。首版写入支持本地 FLAC、MP3、M4A/MP4、OGG Vorbis；文件变化则拒绝原预览，部分失败停止后续文件、不自动重试。规则参照 [Salt Player 元数据规范](https://moriafly.com/standards/metadata.html)，外部 CLI/MCP 共用工具与确认边界；
  - `timer` 可延迟调用全部现有业务工具，例如「一分钟后切歌」「先播放，半小时后暂停」「十分钟后调低音量」。支持 1 秒至 24 小时、多任务并存、按 ID 查询/取消/替换；高风险操作先确认再计时，到期直接执行并将结果送回原会话。跨对话有效，播放器退出或插件停用取消等待任务，不恢复、不循环，也不需要模型保持连接；
  - 不支持 Tool Calling 的模型自动降级为兼容模式。
- **推荐歌单卡片深度联动 SPW**：
  - 选歌完成后在对话中生成持久化歌单卡片，支持 **立即播放**（可选自动切换列表循环）、**追加到队列**、**存为 SPW 原生歌单**；
  - 展开曲目列表后可点击任意单曲播放，悬停支持 **下一首** 播放或 **×** 剔除单曲微调（自动持久化）。
- **在线检查更新与快捷直达设置**：
  - 页面右上角提供齿轮按钮直达插件配置页，配置页内置「检查更新」自动检测 GitHub Releases 最新版本。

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
