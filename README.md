# Aura · SPW AI 音乐助手

[![Release](https://img.shields.io/github/v/release/Justmeowmeow/spw-ai-assistant?include_prereleases&style=flat-square)](https://github.com/Justmeowmeow/spw-ai-assistant/releases)
[![License](https://img.shields.io/github/license/Justmeowmeow/spw-ai-assistant?style=flat-square)](LICENSE)

**Aura** 是融入 Salt Player for Windows 的 AI 音乐助理，让你用自然语言探索音乐、控制播放和管理本地曲库。它把音乐推荐、歌单整理、标签与封面编辑、文件管理和定时操作带入对话，也能通过 CLI / MCP 与外部 AI 助手协作。

![Aura 首页：展示当前歌曲封面，并提供「聊聊这首」与「接着听」入口](docs/images/aura-home.png)

从正在听的歌开始，聊聊音乐，或让 Aura 为你接着选歌。

## 功能特性

- **融入播放器**：原生内嵌界面，跟随浅色、深色主题，可选择侧栏或顶部入口。
- **自由选择模型**：支持 DeepSeek、OpenAI、Claude、Gemini 等服务、自定义 API 和本地 Ollama；可使用 ChatGPT 登录，并保存、切换多组预设。
- **流畅的聊天体验**：思考过程展示、思考强度切换、快捷指令、多会话历史，支持编辑重发、重新生成与 Markdown 排版。
- **记住你的偏好**：明确保存选歌与整理规则，跨会话、跨模型使用，可在设置的「本地记忆」中编辑、删除或清空。
- **发现好音乐**：结合本地曲库、当前播放、歌词和听歌记录分析品味、推荐歌曲；推荐歌单可直接播放、加入队列或保存。
- **用对话控制播放**：播放、暂停、切歌、调节音量与倍速，管理队列、原生歌单、收藏和曲库文件夹。
- **整理音乐资料**：批量编辑文件标签，查询在线元数据，预览并更换封面，导入、合并和去重歌单。
- **检查与整理曲库**：查找失效条目和重复候选，按需移动、重命名文件，移出曲库或送入系统回收站。
- **安排定时操作**：例如「半小时后暂停」或「十分钟后调低音量」，支持查询、取消和替换任务；退出播放器会取消等待中的任务。
- **连接外部 AI 助手**：通过 Windows 原生 CLI 和 MCP 接入其他智能体，安装与使用见 [接入指南](cli/README.md)。

标签、封面和文件整理等操作会先展示预览，确认后执行。具体用法与限制可在插件顶部的「用户手册」中查看，插件设置中也可检查更新。

## 使用示例

### 从一首歌，找到下一份歌单

告诉 Aura 你想听的风格，或以喜欢的歌曲为起点，从本地曲库中挑选相近的音乐。生成歌单后，点击卡片上的「立即播放」才会起播；也可以加入队列或保存为 SPW 歌单。

![以齐豫的《送别》为起点推荐相近音乐，生成可播放、加入队列或保存的歌单卡片](docs/images/aura-music-discovery.png)

### 一句话，把文件夹整理成歌单

例如「帮我根据音乐库子文件夹分组生成歌单」。Aura 会将曲库中的文件夹分组创建为 SPW 原生歌单，并列出结果，方便从播放器侧栏直接打开。

![按音乐库子文件夹创建六个 SPW 原生歌单，并在对话中列出各歌单的曲目数量](docs/images/aura-folder-playlists.png)

### 批量修改标签，确认后再写入

用对话说明要修改的歌曲和字段，例如统一一批歌曲的曲风。Aura 会先生成修改卡片，可展开核对每首歌的原值与新值，也可点击「修改预览」排除单曲、调整新值；保存并核对新预览后，再确认写入音频文件。

![批量修改歌曲曲风前的待确认卡片，提供展开审阅、确认执行和取消按钮](docs/images/aura-tag-review.png)

## 快速上手

1. 前往 [Releases](https://github.com/Justmeowmeow/spw-ai-assistant/releases) 下载最新的 `.spmod` 插件包，在 Salt Player for Windows 的「设置 → 模组管理」中本地导入并启用。
2. 授权插件所需的 `library-read` 与 `class-transform` 权限。
3. 在「设置 → 模组管理 → Aura」中点击 **「模型与预设管理」**：
   - 选择 **服务商预设**（如 DeepSeek、OpenAI、ChatGPT 订阅（OAuth）或本地 Ollama）；
   - 填写 **API Key**（ChatGPT 订阅可直接点击「使用 ChatGPT 登录」，本地 Ollama 可留空）；
   - 点击 **模型** 下拉栏自动拉取并点选可用模型，点击 **测试连接** 验证后 **保存并启用** 即可使用。

### 随时查阅用户手册

点击 Aura 顶部的「用户手册」，即可查看模型配置、功能示例、操作确认与外部 AI 助手接入说明；手册内置于插件，可离线查阅。

![Aura 内置用户手册：首次连接步骤、提问示例和按功能分类的页面导航](docs/images/aura-user-guide.png)

## 所需权限与隐私说明

- `library-read`：通过公开接口读取本地曲库元数据与当前播放信息。
- `class-transform`：用于内嵌界面、路由联动和宿主操作。Aura 可控制播放、修改歌单与曲库数据，也可编辑音频标签和封面、移动文件或送入回收站；标签、封面及文件整理等高风险操作会先展示预览，确认后执行。
- **隐私与密钥安全**：对话及工具所需的曲库信息会发送至你配置的模型服务。模型列表、账号登录、检查更新和在线元数据/封面查询也会访问对应服务，插件不内置第三方中转服务器。API Key、OAuth 凭据、预设和对话历史保存在本机，目前凭据为明文存储；请勿公开分享 `~/.spw-ai-assistant/` 或 SPW 插件数据目录。
- **本地诊断日志**：记录近期启动、兼容性、错误类型及请求大小、耗时和工具结果计数；在插件设置的「关于 Aura → 导出日志」中保存文件，并自动在文件管理器中选中。日志不收集对话正文、个人记忆、歌曲、用户文件路径或密钥，也不会自动上传；建议复现问题后立即导出。

## 开源协议

当前版本采用 [Apache-2.0 许可](LICENSE)。第三方组件及运行库声明见 [第三方声明](THIRD_PARTY_NOTICES.md)，对应版本源码随发布提供。

## CLI / MCP 接入

Windows 原生客户端无需安装 Python，接入方式见 [CLI / MCP 使用说明](cli/README.md)。

<details>
<summary>从源码构建</summary>

构建环境：JDK 25、Rust 1.100.1（Windows x64 GNU）。使用仓库自带的 Gradle Wrapper，依赖由 Gradle 与 Cargo 下载。

```powershell
cargo build --manifest-path cli/Cargo.toml --release --locked
.\gradlew.bat test plugin -PrequireNativeCli=true --no-daemon
```

插件输出到 `build/libs/`，原生客户端输出到 `cli/target/release/aura.exe`。修改宿主桥接或界面后，还需对实际 SPW 归档运行 `scripts/verify-abi.ps1 -RequireHost -SpwHostArchive <宿主归档路径>`；公开 CI 不包含商业宿主归档。

更新日志在 [GitHub Releases](https://github.com/Justmeowmeow/spw-ai-assistant/releases) 维护。发布新版本时先创建与版本标签对应的 Release 草稿并填写正文，再推送标签；发布流程会读取该正文，缺失时停止发布。

</details>
