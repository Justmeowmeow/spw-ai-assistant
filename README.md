# SPW AI 音乐助手（Salt Player for Windows 插件）

基于 [spw-workshop-api](https://github.com/Moriafly/spw-workshop-api) 开发的 Salt Player for Windows 创意工坊插件，纯公开 API 实现，支持自定义 OpenAI 兼容接口，结合本地曲库进行音乐品味问答与智能选歌，并一键导出 `.m3u8` 歌单。

## 功能特性

- **自定义 AI 接口**：支持任意 OpenAI 兼容 API（OpenAI、DeepSeek、SiliconFlow、Gemini 兼容端点、Ollama 等），可在 SPW 插件设置页或助手窗口内直接配置。
- **本地曲库感知问答**：自动统计全库画像（歌手、曲风、年代分布、收藏样本），并支持读取当前播放歌曲与歌词片段。
- **大曲库智能检索（Tool Calling）**：AI 可按关键词、歌手、曲风、年份区间、仅收藏等条件检索本地曲库，避免大曲库爆 Token 或编造歌名；不支持 Tool Calling 的模型会自动降级为兼容模式。
- **一键导出 `.m3u8` 歌单**：AI 推荐歌单会在右侧展示为可勾选列表，支持修改歌单名、取消勾选不需要的曲目，一键导出标准 UTF-8 `.m3u8` 文件并在资源管理器中定位，方便导入 Salt Player 播放。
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

构建产物位于：

```text
build/libs/plugin-com.spw.ai.assistant-1.0.0.spmod
```

在 Salt Player for Windows 的「创意工坊 / Mod 管理」中本地导入该 `.spmod` 文件，启用并勾选授权 `library-read` 与 `key-bindings` 即可使用。
