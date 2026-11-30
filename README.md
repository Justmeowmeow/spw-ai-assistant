# SPW AI 音乐助手（Salt Player for Windows 插件）

基于 [spw-workshop-api](https://github.com/Moriafly/spw-workshop-api) 开发的 Salt Player for Windows 创意工坊插件，纯公开 API 实现，支持自定义 OpenAI 兼容接口与多组 API 预设切换、SSE 流式对话，结合本地曲库进行音乐品味问答与智能选歌，并一键导出 `.m3u8` 歌单。

## 功能特性

- **自定义 AI 接口与多组预设**：支持任意 OpenAI 兼容 API（OpenAI、DeepSeek、SiliconFlow、Gemini 兼容端点、本地 Ollama 免 Key 端点等），支持在窗口顶部一键切换预设，并在「API 设置」弹窗内新建/删除预设、编辑自定义系统提示词与测试连接。
- **SSE 流式输出**：对话回答支持实时打字机流式渲染，支持随时点击「停止」立即中止请求。
- **本地曲库感知问答**：自动统计全库画像（歌手、曲风、年代分布、收藏样本），并支持读取当前播放歌曲与歌词片段。
- **大曲库智能检索（Tool Calling）**：AI 可按关键词（支持多词相关性排序）、歌手、曲风、年份区间、仅收藏等条件检索本地曲库，避免大曲库爆 Token 或编造歌名；不支持 Tool Calling 的模型会自动降级为兼容模式。
- **对话历史本地持久化**：自动保存对话上下文与聊天记录，重启 Salt Player 后无缝恢复，支持一键清空。
- **一键导出 `.m3u8` 歌单与导出历史**：AI 推荐歌单会在右侧展示为可勾选列表，支持修改歌单名、取消勾选不需要的曲目，一键导出标准 UTF-8 `.m3u8` 文件并在资源管理器中定位，同时可在「导出记录」中随时回顾或定位历史歌单。
- **快捷呼出**：默认应用内快捷键 `Ctrl + Alt + A`（可在 SPW 快捷键管理中修改），也可在插件设置页点击按钮打开。

## 所需权限

- `library-read`：读取本地曲库元数据与当前播放歌曲信息（只读）。
- `key-bindings`：注册打开助手窗口的快捷键。

## 构建 `.spmod` 插件包

前置要求：安装 **JDK 25**（或安装任意 JDK 17+，Gradle 会通过 Foojay Toolchain 自动下载 JDK 25）。

在项目根目录执行：

```powershell
.\gradlew.bat plugin
```

运行单元测试：

```powershell
.\gradlew.bat test
```

构建产物位于：

```text
build/libs/plugin-com.spw.ai.assistant-1.1.0.spmod
```

在 Salt Player for Windows 的「创意工坊 / Mod 管理」中本地导入该 `.spmod` 文件，启用并勾选授权 `library-read` 与 `key-bindings` 即可使用。
