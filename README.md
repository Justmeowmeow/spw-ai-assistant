# SPW AI 音乐助手（Salt Player for Windows 插件）

基于 [spw-workshop-api](https://github.com/Moriafly/spw-workshop-api) 开发的 Salt Player for Windows（SPW `>= 1.19.0`）创意工坊插件。采用纯公开 API、零侵入架构，支持主流模型厂商一键选择与多组 API 预设切换、SSE 流式对话，结合本地曲库进行音乐品味问答与智能选歌，并一键导出标准 `.m3u8` 歌单。

## 功能特性

- **开箱即用的模型厂商选择**：内置 **DeepSeek、OpenAI、Gemini（Google）、SiliconFlow（硅基流动）、通义千问（阿里云百炼）、智谱 AI（BigModel）、Moonshot（Kimi）、OpenRouter、本地 Ollama（免 Key）** 以及 **自定义兼容端点**，选择厂商即自动匹配 Base URL，无需手填接口地址。
- **自动获取模型列表 & 一键测试连接**：在 SPW 插件设置页与助手窗口「API 设置」弹窗中，均支持拉取当前厂商可用模型（带关键词搜索筛选）并一键测试连通性与响应耗时。
- **多组 API 预设切换**：支持按厂商模板创建与管理多套配置，可在助手窗口顶部下拉框一键切换不同模型服务。
- **SSE 流式对话输出**：支持打字机式实时流式渲染，对话过程中可随时点击「停止」立即中止网络请求。
- **本地曲库感知与品味问答**：自动构建曲库统计画像（总曲数、收藏数、Top 歌手、Top 曲风、年代分布、常见专辑与收藏样本），并支持读取当前播放歌曲与歌词片段。
- **大曲库智能检索（Tool Calling）**：向 AI 暴露 `get_library_summary`、`get_current_playing`、`search_tracks`（支持多词相关性排序）、`sample_tracks`、`propose_playlist` 五个本地工具，杜绝编造曲库里不存在的歌名；不支持 Tool Calling 的模型自动降级为兼容模式。
- **对话历史本地持久化**：自动保存对话上下文与聊天记录，重启 Salt Player 后无缝恢复，支持一键清空。
- **可勾选歌单预览、M3U8 导出与导出历史**：AI 推荐歌单展示在右侧面板，支持编辑歌单标题、勾选/取消曲目、一键导出 UTF-8 `.m3u8` 并在 Windows 资源管理器中高亮定位，同时可在「导出记录」中随时回顾或定位历史歌单。
- **快捷呼出**：默认应用内快捷键 `Ctrl + Alt + A`（可在 SPW 快捷键管理中自定义），也可在插件设置页点击按钮打开。

## 快速上手

1. 在 Salt Player for Windows 的「创意工坊 / Mod 管理」中导入 `.spmod` 插件包并启用。
2. 勾选授予本插件的 `library-read` 与 `key-bindings` 权限。
3. 在插件设置页或按 `Ctrl + Alt + A` 打开助手窗口点击「API 设置」：
   - 选择 **模型厂商**（如 DeepSeek、OpenAI 或本地 Ollama）；
   - 填写 **API Key**（本地 Ollama 可留空）；
   - 点击 **获取并选择模型** 选择模型，再点击 **测试连接** 验证即可开始使用。

## 所需权限与隐私说明

- `library-read`：只读访问本地曲库元数据与当前播放歌曲信息，不对本地音频文件或 SPW 数据库执行任何写入操作。
- `key-bindings`：注册打开 AI 助手窗口的应用内快捷键。
- **隐私与密钥安全**：插件不内置任何第三方中转服务器，仅在你主动提问时将必要的曲库统计或检索结果发送至你配置的 API 地址；API Key、多组预设与本地历史仅保存在本机配置目录（`~/.spw-ai-assistant/` 与 SPW 插件配置目录）中，请妥善保管，切勿将配置文件公开分享。

## 本地构建与测试

前置要求：安装 **JDK 25**（或任意 JDK 17+，Gradle 会通过 Foojay Toolchain 自动下载 JDK 25）。

在项目根目录执行：

```powershell
# 构建 .spmod 插件包
.\gradlew.bat plugin

# 运行单元测试
.\gradlew.bat test
```

构建产物位于：

```text
build/libs/plugin-com.spw.ai.assistant-1.1.0.spmod
```
