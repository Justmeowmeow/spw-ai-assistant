# Aura · SPW AI 音乐助手

[![Release](https://img.shields.io/github/v/release/Justmeowmeow/spw-ai-assistant?include_prereleases&style=flat-square)](https://github.com/Justmeowmeow/spw-ai-assistant/releases)
[![License](https://img.shields.io/github/license/Justmeowmeow/spw-ai-assistant?style=flat-square)](LICENSE)

**Aura** 是一款基于 [spw-workshop-api](https://github.com/Moriafly/spw-workshop-api) 开发的 Salt Player for Windows（SPW `1.19.3.0`）AI 音乐助手插件。原生内嵌于 Salt Player 界面中，支持自定义 OpenAI 兼容 API 与多组预设管理、SSE 流式对话与 Markdown（含表格）渲染，结合本地曲库进行音乐品味分析与智能选歌，并支持一键将推荐歌单载入 SPW 当前播放队列开播。

## 功能特性

- **原生内嵌 Compose 界面**：
  - 自动跟随 Salt Player 浅色 / 深色主题与宿主字体，支持原生过渡动画与防底层穿透拦截；
  - 支持在插件设置中一键切换入口位置：**左侧栏入口** 或 **顶部标题栏图标**（保存后实时自动切换，无需重启）；
  - 与「听歌统计（SPW-Listen-Stats）」、TagWorkbench 等第三方插件友好共存，支持路由联动与单选高亮互斥。
- **开箱即用的多厂商预设与动态模型拉取**：
  - 内置 **DeepSeek、OpenAI、Gemini（Google）、SiliconFlow（硅基流动）、通义千问（阿里云百炼）、智谱 AI（BigModel）、Moonshot（Kimi）、OpenRouter、本地 Ollama（免 Key）** 以及 **自定义兼容端点**；
  - 在「模组管理 → 插件配置 → 模型与预设管理」中统一管理多套预设，点击模型下拉栏自动拉取当前接口全部可用模型，点击即启用，并支持一键测试连接与未保存修改提醒。
- **SSE 流式对话 & 完整 Markdown 渲染**：
  - 支持实时流式输出与随时点击停止；
  - 内置零依赖 Markdown 渲染器，支持标题、列表、引用、行内代码/代码块与 **自适应列宽表格**，并支持一键复制 AI 回复；
  - 空对话首屏展示 2×2 快捷推荐卡片，开聊后自动收起释放阅读空间。
- **本地曲库感知与大曲库 Tool Calling**：
  - 向 AI 暴露 `get_library_summary`、`get_current_playing`、`search_tracks`、`sample_tracks`、`propose_playlist` 五个本地工具，基于真实曲库元数据回答品味分析、当前播放解读与场景选歌，杜绝编造不存在的歌曲；
  - 不支持 Tool Calling 的模型自动降级为兼容模式。
- **推荐歌单卡片与一键写入播放队列**：
  - AI 选歌完成后在对话中生成持久化歌单卡片（重启 SPW 仍保留），可展开浏览全部曲目或点播任意单曲；
  - 点击卡片「立即播放」再替换 SPW 当前播放队列并立即起播，避免生成过程中打断当前听歌；
  - 插件设置提供「播放推荐歌单时自动切换为列表循环」开关（默认开启，可按需关闭保持原播放模式）。
- **快捷呼出与在线检查更新**：
  - 默认应用内快捷键 `Ctrl + Alt + A`（可在 SPW 快捷键管理中自定义）；
  - 页面右上角提供齿轮按钮直达插件配置页，配置页内置「检查更新」自动检测 GitHub Releases 最新版本。

## 快速上手

1. 前往 [Releases](https://github.com/Justmeowmeow/spw-ai-assistant/releases) 下载最新的 `.spmod` 插件包，在 Salt Player for Windows 的「设置 → 模组管理」中本地导入并启用。
2. 授权插件所需的 `key-bindings`、`library-read` 与 `class-transform` 权限。
3. 在「设置 → 模组管理 → Aura / AI 音乐助手」中点击 **「模型与预设管理」**：
   - 选择 **服务商预设**（如 DeepSeek、OpenAI 或本地 Ollama）；
   - 填写 **API Key**（本地 Ollama 可留空）；
   - 点击 **模型** 下拉栏自动拉取并点选可用模型，点击 **测试连接** 验证后 **保存并启用** 即可使用。

## 所需权限与隐私说明

- `library-read`：只读访问本地曲库元数据与当前播放歌曲信息，不修改本地音频文件或曲库数据库。
- `key-bindings`：注册打开 Aura 助手页面的应用内快捷键。
- `class-transform`：用于在 Salt Player 原生界面中嵌入左侧栏 / 顶部标题栏入口与主对话页面，并联动路由切换与播放队列载入。
- **隐私与密钥安全**：插件不内置任何第三方中转服务器，仅在你主动提问时将必要的曲库统计或检索结果发送至你配置的 API 地址；API Key、多组预设与对话历史仅保存在本机用户目录（`~/.spw-ai-assistant/` 与 SPW 插件数据目录）中，请勿将本地配置文件公开分享。

## 开源协议

本项目基于 [Apache-2.0](LICENSE) 协议开源。
