# Aura 原生 CLI / MCP 接入指南（v1.4.2）

外部 Agent 可以直接调用工具完成查询与明确的播放任务，也可以通过 `chat` / `aura_chat` 委派给 Aura 内部模型。委派生成的推荐卡片等待用户在 Aura 页面点击播放；不要用其他工具自动播放刚生成的推荐。需要直接播放时，查询真实曲目后使用已有播放或队列工具。

`timer` 与内嵌对话使用同一工具入口。例如调用 timer 的 arguments：

```json
{"action":"start","seconds":60,"tool_name":"control_playback","arguments":{"action":"next"}}
```

返回 `tasks[].id` 是任务 ID；查询用 `{"action":"status","task_id":"实际返回的ID"}`，列出用 `{"action":"list"}`，取消用 `{"action":"cancel","task_id":"实际返回的ID"}`。替换用 `action=replace`，同时提供旧 task_id、新 seconds、tool_name 和 arguments，成功返回新 ID。start 不覆盖旧任务。

任务可调用其余全部业务工具，按原规则确认高风险操作；确认前没有安排任务，确认后才开始计时。外部调用按 ID 获取结果、提案和 `outcome_unknown`；内嵌聊天创建的任务还会反馈原会话。退出播放器或停用插件取消等待任务，不恢复、不循环、不重新调用模型。

参考 Amane 的极简引导模式：**你只需要开启开关并复制一句话发给你的 Agent**，Agent 会自动访问本地引导地址完成 CLI 与 `aura-spw` Skill 安装（也支持顺手注册原生 MCP），全程无需手工编写冗长提示词，也无需粘贴 token。

---

## 一句话接入（推荐）

1. 在 Salt Player for Windows 中打开 **「模组管理 → Aura 设置」**（或直接点 Aura 页面右上角齿轮 → 切到 **「Agent 接入」** 标签页）；
2. 打开 **「开启外部智能体 CLI / MCP 本地控制接口」**（默认关闭，仅监听本机 `127.0.0.1`，默认端口 `18421`）；
3. 点击 **「复制」**，将这一句话直接发给 **Claude Code / Codex / dsh / Cursor / Antigravity**：

```text
访问 http://127.0.0.1:18421/api/agent-guide 并按其中步骤进行
```

*(若 `18421` 端口已被占用，Aura 会自动选择空闲端口并在界面与复制结果中填入实时端口。)*

---

## 这句话背后会自动完成什么？

1. Agent 访问本地 `GET /api/agent-guide`（只读引导文档，**绝不包含 token**）；
2. Agent 自动从本机 Aura 下载 Rust 原生 `aura.exe`、`aura.cmd` 及随附许可 到 `~/.spw-ai-assistant/bin/`；
3. Agent 运行 `~/.spw-ai-assistant/bin/aura.exe install-skill`，自动将 `aura-spw` Skill（`SKILL.md`）安装到本机已存在的 Agent skills 目录（`~/.claude/skills/`、`~/.codex/skills/`、`~/.agents/skills/`、`~/.cursor/skills/`、`~/.spw-ai-assistant/skill/`）；
4. 如客户端支持原生 MCP，引导文档同时给出了可直接执行的 `claude mcp add` / Codex `config.toml` 配置；
5. CLI 自动读取本机 `~/.spw-ai-assistant/bridge.json` 中的随机 Bearer Token 完成校验，**token 永远不出现在对话里**。

---

## 安全说明

- **默认关闭**：未开启开关时不监听任何本地端口；关闭开关或退出 SPW 时将 `bridge.json` 标记为停止并清空端口与 token。
- **防跨站 / 防重绑定**：严格限制 `127.0.0.1` 回环绑定、校验 `Host` 白名单、拒绝任何带 `Origin` 头的浏览器请求，全部 `/v1/*` 控制端点均须常量时间校验 256-bit 随机 Bearer Token。
- **高风险二次确认**：删除歌单、清空队列、从歌单移出曲目、批量取消收藏（≥3 首）均受服务端确认保护，返回带 ID 的预览，经你明确同意后通过 `aura confirm <action_id>` 执行（MCP 使用 `aura_confirm_action`）；移出曲库保留原文件；`trash_track_files` 可将选定音频移入系统回收站，失败不退回永久删除。


## 操作预览与确认

元数据工具使用同一 `call` 入口。先检索真实编号，再读取文件标签：

```powershell
./aura.exe --json call get_track_metadata '{"track_indices":[1,2]}'
./aura.exe --json call get_metadata_genres '{}'
./aura.exe --json call search_metadata_candidates '{"track_indices":[1],"sources":["itunes","netease"],"limit":5}'
./aura.exe --json call edit_track_metadata '{"edits":[{"track_index":1,"fields":{"album":"用户指定的专辑名","genre":"Jazz/Soul"}},{"track_index":2,"fields":{"comment":""}}]}'
```

示例编号须替换为当前查询的真实编号；最后一条只返回逐首改前/改后预览。审阅后用 `confirm` 批准返回的原 ID。每次最多 20 首，可逐首修改标题、艺术家、专辑、专辑艺术家、曲风、年份、音轨号/总数、碟号/总数和备注。所有字段值用字符串；缺省不变、空字符串清空，不能使用 null。艺术家/曲风推荐 / 分隔，保留 AC/DC 等原名；年份如 `"2025"`，序号和总数分别用 `"1"`、`"12"`，不能写成 `"1/12"`。

流派目录使用 SPW 原生列表；先调用 get_metadata_genres，写入只接受目录值或原生别名，空字符串可清空。在线查询会将歌曲标题和艺术家发送到所选 iTunes/网易云服务，仅返回带出处的候选；核对版本与差异后再生成编辑预览，不自动写入。当前版本按 Apache-2.0 分发，第三方组件及运行库许可见根目录 THIRD_PARTY_NOTICES.md 与 cli/RUNTIME-NOTICES.html。

文件标签支持本地 FLAC、MP3、M4A/MP4、OGG Vorbis，文字编辑保留封面；封面使用独立的 `track_cover` 预览与写入，不支持远程/CUE 虚拟音轨。MP3 保留总数并清空序号可能读取到占位值 `0`。文件变化使原预览失效；批量失败会停止后续文件，已调用文件尝试刷新曲库，不跨文件回滚。`outcome_unknown=true` 时先用读取工具核实，禁止自动重试；曲库刷新失败不代表文件未写入。MCP 自动暴露同一 schema，文件编辑也可由 `timer` 延迟调用，先确认再开始计时。

元数据确认响应的 `pending_action.metadata_preview` 保留原预览，可选 `metadata_result` 包含 `tracks[{index,status,message}]` 与 `refresh_message`。逐首状态为 `VERIFIED`、`FAILED`、`UNKNOWN` 或 `NOT_EXECUTED`；不要从整批 ok 推断每首结果，刷新失败也不代表已核实文件写入失败。旧记录可能没有逐首结果。

高风险调用会返回 `requires_confirmation=true` 与 `pending_action.id`。审阅影响范围后执行 `aura confirm <id>`，放弃则用 `aura cancel <id>`。确认绑定原预览：不得重新调用原工具代替确认，因为两次调用之间曲库可能刷新。重复确认同 ID 不重复执行；过期或目标变化时重新生成预览。重启后旧 ID 失效，UNKNOWN 状态先检查播放器再决定下一步。

底层端点：`POST /v1/actions/confirm` 或 `/v1/actions/cancel`，JSON 为 `{"action_id":"..."}`。旧 `/v1/tools/call` 的 `confirm=true` 不再绕过预览。CLI `call --yes` 兼容保留，仅用于用户已经明确授权的当前一次调用；内部先生成预览，再确认服务返回的 ID。它不能替代对以前另一份预览的批准。

MCP 自动转发服务端工具 schema，另提供 `aura_confirm_action` / `aura_cancel_action`；提案结果保留结构化 ID。MCP 支持 2025-11-25、2025-06-18、2025-03-26、2024-11-05 版本协商；未知版本返回服务端支持的 2025-11-25，不盲目回显。完成 initialize 与 notifications/initialized 后调用工具。单个 MCP 会话最多并发 4 个 Bridge 请求，查询可并行，宿主写入仍由服务端串行；ping 和取消通知在等待期间保持响应，超过上限返回 busy，不静默排队。取消只结束客户端等待，不撤销 SPW 已收到的操作，不自动重试。封面作为 MCP image 返回，审阅信息及原 ID 保留在 text JSON 中。

Rust 是主实现；原 `aura.py` 只转发给同目录可执行文件，保留旧接入命令，需重新按引导下载完整客户端。普通使用无需 Python/Rust 运行时；Python 仅用于离线合同测试。所有业务工具 schema 仍来自 SPW Bridge，没有在 Rust 中重建曲库、确认、定时器或宿主写入逻辑。

构建（已验证 Rust 1.100.1，依赖由 Cargo.lock 锁定）：

```powershell
cargo fmt --manifest-path cli/Cargo.toml --check
cargo clippy --manifest-path cli/Cargo.toml --locked --all-targets -- -D warnings
cargo build --release --locked --manifest-path cli/Cargo.toml
python -B -m unittest discover -s cli -p "test_*.py"
./gradlew.bat test plugin -PrequireNativeCli=true
```

Windows GNU 工具链可使用官方 rust-mingw 中的自包含链接器：把其 `lib/rustlib/x86_64-pc-windows-gnu/bin/self-contained` 加到当前终端 PATH，并设置 `CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER=x86_64-w64-mingw32-gcc.exe`；不需要把它写入全局 PATH。Windows MSVC 工具链使用已安装的标准链接器。代码没有额外 C/C++ 构建依赖。发布 CI 使用固定 Rust 1.100.1 / Windows x64 GNU，并同时生成 `.spmod`、客户端 ZIP 与完整对应源码 ZIP；更换编译器时须核对 RUNTIME-NOTICES.html。

Gradle 会将 `cli/target/release/aura.exe` 附入插件；`-PrequireNativeCli=true` 防止发布时漏包。普通 JVM 开发允许未构建原生客户端，此时下载入口明确返回 404。不要把 target、凭据或真实用户数据放入源码包。

客户端每次请求重读 bridge.json，只允许本机回环地址，直接建立 TCP，不使用系统代理、DNS、重定向或自动重试；只支持本插件已有的 Content-Length / Connection: close 响应协议。响应限 32 MiB，MCP 输入限 256 KiB。传输中断或取消后，已发出的变更结果需在 SPW 核实。

合同测试只使用临时 HTTP Bridge 和进程，不调用模型、不连接真实播放器、不删除音频；临时夹具保留在 `.tmp/test-data/cli-native/`。
