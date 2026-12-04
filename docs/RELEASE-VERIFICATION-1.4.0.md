# Aura v1.4.0 发布验证

日期：2026-12-04。

本次发布以 v1.4.0 干净源码包为基础。发布前发现本机 SPW 1.20.0 宿主归档与先前验证记录中的归档不同，因此重新定位集中符号表，而非沿用旧报告认定兼容。

## 构建与宿主版本

- Workshop API：`0.1.0-dev25`，上游标签提交 `0081b223ded408bed66f400b06889fb3b11f08b0`。
- Kotlin / Compose Compiler：`2.4.20`；Compose Multiplatform：`1.13.0`。
- [dev25 更新日志](https://github.com/Moriafly/spw-workshop-api/releases/tag/0.1.0-dev25)列出 Compose Multiplatform 1.13.0、Salt UI 3.1.0 升级，并要求 UI 插件与宿主 Kotlin / Compose Compiler 保持一致。dev24 至 dev25 的源码差异仅涉及版本目录、JitPack 与依赖仓库配置，没有新增业务 API。插件继续通过宿主复用 Compose 与 Salt UI，不打入第二份运行时。
- 本机宿主产品版本：`1.20.0`；`app/ffmpeg-x64.dll` SHA-256：`B84D89E497AD379BDB4649B789CF384CED44CD3253CC69815239150F388FD9AC`。验证前后哈希一致。
- 此前文档中的 `338ABAD0A9B47F90E96C1A99908BA517EE379E9FEB8ECB9F889693E8B30673E3` 属于另一份归档；同版本号不代表混淆符号完全一致。

## 适配依据

`SpwHostSymbols.kt` 集中更新主页面、导航单例、侧栏及路由项、侧栏样式、顶栏、导航背景、播放模式及插入模式、歌单仓库/排序/协程块、文件夹仓库和增量扫描入口。没有新增分散的混淆字面量或全包运行时扫描。

页面入口按 Compose trace 名称、方法描述符及实际调用位置定位；导航背景方法继续读取宿主深浅色配置及对应颜色。播放枚举按 PlaybackController 的参数类型与枚举名核对。歌单仓库按 PlaylistUpdate、原生 Playlist/Track 参数及 Room 写入调用链核对；文件夹入口沿 AppDatabase、Folder 与 DAO 调用链核对；增量扫描入口沿 MusicLibraryManager 的文件夹读取、路径扫描和 RepoService.addOrUpdateTracks 调用链核对。未仅凭相似类名或同签名方法选择写入接口。

## 本地验证结果

- Rust 1.100.1 / Windows x64 GNU：`cargo fmt --check`、`cargo clippy --locked --all-targets -- -D warnings`、`cargo build --release --locked` 通过。
- Windows CI 显式使用 `-C link-self-contained=yes`，使用 Rust 随附的 CRT 对象与系统导入库，避免 runner 环境探测导致链接时缺少 `crt2.o` / 系统库。
- `gradlew test plugin -PrequireNativeCli=true --no-daemon`：18 个 JVM 套件、200 项测试，失败、错误、跳过均为 0；宿主符号校验器的合法契约及 18 个失败夹具通过。
- CLI/MCP：26 项合同测试通过。
- CI 定时工具回归显式注入离线元数据响应，避免真实 iTunes / 网易云请求超过测试的 3 秒等待期限；仍核对两个来源都被调用。
- `verify-abi.ps1 -RequireHost`：直接 Compose / Workshop API / Skia 缺失 0，禁止 JRE 调用 0；208 项集中宿主契约失败 0、跳过 0。
- 使用独立 ClassLoader 加载真实宿主类，在虚构对象上验证 6 个媒体 getter、实际泛型队列包装与 7 个播放枚举值通过，没有加载实际用户曲库或执行播放器写操作。
- 从真实宿主字节码提取 Room 建表 SQL，在内存 SQLite 中核对歌单曲目关联、已移除过滤、计数、文件夹与听歌行为查询。

这些结果不替代实机 UI、真实文件标签/回收站、Room 通知、扫描状态与宿主缓存更新验收。本次未向播放器安装候选插件，未修改用户曲库。旧版 SPW 1.19.3.0 及其他哈希的同版本发行包未在本轮重新验证。

## 发布内容与日志

Release 同时提供 `.spmod`、对应干净源码 ZIP、Windows x64 原生 CLI ZIP；许可、第三方声明与 CLI 运行时声明随相应产物分发。源码扫描覆盖待提交文件、已有 Git 历史文件对象及提交说明，未发现所扫描的凭据模式；本地预设、对话、OAuth 与 Bridge 凭据不进入提交或源码包。

`CHANGELOG.md` 以用户提供的版本日志为基础，1.4.0 补充 dev25 与当前宿主重新适配记录。标签 workflow 从对应章节生成 Release 正文，校验标签与 Gradle 版本一致。已有 5 个旧版本 Release 按同一日志更新正文，保留标签、名称、发布状态和附件。
