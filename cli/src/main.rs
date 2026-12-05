mod bridge;
mod mcp;
mod skill_file;

use bridge::{Cancellation, Reply};
use clap::{Parser, Subcommand};
use serde_json::{Value, json};
use std::{fs, path::PathBuf};

#[derive(Parser)]
#[command(
    name = "aura",
    version = env!("AURA_VERSION"),
    about = "Salt Player / Aura 本地 CLI 与 MCP；直接工具调用无需配置模型"
)]
struct Cli {
    #[arg(long, global = true)]
    json: bool,
    #[command(subcommand)]
    command: Command,
}
#[derive(Subcommand)]
enum Command {
    /// 查看连接、播放状态与曲库规模
    Status,
    /// 读取全部工具和实时参数定义
    Tools,
    /// 按原操作 ID 确认已经审阅的预览
    Confirm { action_id: String },
    /// 取消指定的待确认预览
    Cancel { action_id: String },
    /// 直接调用任意 Aura 工具
    Call {
        name: String,
        #[arg(default_value = "{}", allow_hyphen_values = true)]
        args: String,
        #[arg(
            long,
            short = 'y',
            help = "仅在明确授权当前调用时，按返回原 ID 一次性确认"
        )]
        yes: bool,
    },
    /// 继续播放
    Play,
    /// 暂停播放
    Pause,
    /// 切换播放/暂停
    Toggle,
    /// 下一首
    Next,
    /// 上一首
    Prev,
    /// 停止播放
    Stop,
    /// 设置音量（0–1）
    Volume {
        #[arg(value_parser = finite_number)]
        value: f64,
    },
    /// 设置倍速（0.5–2）
    Speed {
        #[arg(value_parser = finite_number)]
        value: f64,
    },
    /// 切换 circle / random / repeat_one / circle_end
    Mode { value: String },
    /// 跳转到指定秒数
    Seek {
        #[arg(value_parser = finite_number)]
        seconds: f64,
    },
    /// 搜索真实曲库编号
    Search {
        #[arg(default_value = "")]
        query: String,
        #[arg(long, default_value = "")]
        artist: String,
        #[arg(long, default_value = "")]
        genre: String,
        #[arg(long)]
        favorites: bool,
        #[arg(long, default_value_t = 30)]
        limit: u32,
    },
    /// 查看当前队列
    Queue {
        #[arg(long, default_value_t = 50)]
        limit: u32,
    },
    /// 列出原生歌单
    Playlists,
    /// 查询听歌记录统计
    Stats {
        #[arg(long, default_value = "overview")]
        mode: String,
        #[arg(long)]
        favorites: bool,
        #[arg(long, default_value_t = 30)]
        limit: u32,
    },
    /// 查看音乐库目录
    Folders {
        #[arg(long, default_value = "")]
        parent: String,
        #[arg(long, default_value_t = 3)]
        depth: u32,
    },
    /// 列出文件夹中的歌曲
    FolderTracks {
        folder_path: String,
        #[arg(long)]
        no_recursive: bool,
        #[arg(long, default_value_t = 80)]
        limit: u32,
    },
    /// 添加曲库文件夹
    AddFolder {
        folder_path: String,
        #[arg(long, default_value = "")]
        name: String,
        #[arg(long)]
        no_scan: bool,
    },
    /// 扫描曲库或指定路径
    Scan {
        #[arg(long, default_value="refresh", value_parser=["refresh","rebuild","paths"])]
        mode: String,
        #[arg(long)]
        reread: bool,
        paths: Vec<String>,
    },
    /// 把自然语言请求交给内置 Aura
    Chat { prompt: String },
    /// 安装 Skill 到已存在的 Agent 目录或指定目标
    InstallSkill {
        #[arg(long)]
        target: Vec<PathBuf>,
    },
    /// 启动 MCP stdio 服务
    Mcp,
}

fn finite_number(text: &str) -> Reply<f64> {
    text.parse::<f64>()
        .ok()
        .filter(|n| n.is_finite())
        .ok_or_else(|| "请输入有限数字。".into())
}

fn install_skill(targets: Vec<PathBuf>, cancel: &Cancellation) -> Reply<Value> {
    let bytes = bridge::request("GET", "/api/skill/SKILL.md", None, 15, cancel)?;
    let text = String::from_utf8(bytes).map_err(|_| "Skill 必须是 UTF-8 文本。")?;
    if !text.starts_with("---") || !text.contains("name: aura-spw") {
        return Err("服务返回的 Aura Skill 无效。".into());
    }
    let targets = if targets.is_empty() {
        let home = bridge::home()?;
        let mut paths = vec![home.join(".spw-ai-assistant/skill/SKILL.md")];
        for root in [".claude", ".codex", ".agents", ".cursor", ".gemini/config"] {
            let path = home.join(root);
            if path.is_dir() {
                paths.push(path.join("skills/aura-spw/SKILL.md"));
            }
        }
        paths
    } else {
        targets
    };
    let mut written = Vec::new();
    for path in targets {
        let path = if let Ok(suffix) = path.strip_prefix("~") {
            bridge::home()?.join(suffix)
        } else {
            path
        };
        let result = (|| {
            if let Some(parent) = path.parent().filter(|p| !p.as_os_str().is_empty()) {
                fs::create_dir_all(parent)?;
            }
            skill_file::replace(&path, text.as_bytes())
        })();
        if result.is_err() {
            return Err(format!(
                "Skill 写入失败；此前成功写入 {} 个目标，请核实后重试。",
                written.len()
            ));
        }
        written.push(path.to_string_lossy().into_owned());
    }
    Ok(
        json!({"ok":true,"installed":written,"message":format!("已安装 Aura Skill：\n{}",written.join("\n"))}),
    )
}

fn execute(command: Command, cancel: &Cancellation) -> Reply<Value> {
    use Command::*;
    let (name, args) = match command {
        Status => return bridge::json_request("GET", "/v1/state", None, 30, cancel),
        Tools => return bridge::json_request("GET", "/v1/tools", None, 15, cancel),
        Confirm { action_id } => return bridge::action("confirm", &action_id, cancel),
        Cancel { action_id } => return bridge::action("cancel", &action_id, cancel),
        Call { name, args, yes } => {
            let args = serde_json::from_str(&args).map_err(|_| "无法解析工具参数 JSON。")?;
            return bridge::call(&name, &args, yes, cancel);
        }
        Play => ("control_playback", json!({"action":"play"})),
        Pause => ("control_playback", json!({"action":"pause"})),
        Toggle => ("control_playback", json!({"action":"toggle"})),
        Next => ("control_playback", json!({"action":"next"})),
        Prev => ("control_playback", json!({"action":"previous"})),
        Stop => ("control_playback", json!({"action":"stop"})),
        Volume { value } => (
            "control_playback",
            json!({"action":"volume","volume":value}),
        ),
        Speed { value } => ("control_playback", json!({"action":"speed","speed":value})),
        Mode { value } => ("control_playback", json!({"action":"mode","mode":value})),
        Seek { seconds } => (
            "control_playback",
            json!({"action":"seek","position_ms":(seconds.max(0.0)*1000.0) as u64}),
        ),
        Search {
            query,
            artist,
            genre,
            favorites,
            limit,
        } => {
            let mut args = json!({"limit":limit});
            for (key, value) in [("query", query), ("artist", artist), ("genre", genre)] {
                if !value.is_empty() {
                    args[key] = json!(value);
                }
            }
            if favorites {
                args["favorites_only"] = json!(true);
            }
            ("search_tracks", args)
        }
        Queue { limit } => ("get_playback_queue", json!({"limit":limit})),
        Playlists => ("list_playlists", json!({})),
        Stats {
            mode,
            favorites,
            limit,
        } => (
            "get_listening_stats",
            json!({"mode":mode,"favorites_only":favorites,"limit":limit}),
        ),
        Folders { parent, depth } => {
            let mut args = json!({"max_depth":depth});
            if !parent.is_empty() {
                args["parent_path"] = json!(parent);
            }
            ("list_library_folders", args)
        }
        FolderTracks {
            folder_path,
            no_recursive,
            limit,
        } => (
            "get_tracks_in_folder",
            json!({"folder_path":folder_path,"recursive":!no_recursive,"limit":limit}),
        ),
        AddFolder {
            folder_path,
            name,
            no_scan,
        } => {
            let mut args = json!({"folder_path":folder_path,"scan_immediately":!no_scan});
            if !name.is_empty() {
                args["custom_name"] = json!(name);
            }
            ("add_library_folder", args)
        }
        Scan {
            mut mode,
            reread,
            paths,
        } => {
            if !paths.is_empty() && mode == "refresh" {
                mode = "paths".into();
            }
            let mut args = json!({"mode":mode,"reread_existing":reread});
            if !paths.is_empty() {
                args["paths"] = json!(paths);
            }
            ("scan_library", args)
        }
        Chat { prompt } => {
            return bridge::json_request(
                "POST",
                "/v1/chat",
                Some(&json!({"prompt":prompt})),
                190,
                cancel,
            );
        }
        InstallSkill { target } => return install_skill(target, cancel),
        Mcp => unreachable!(),
    };
    bridge::call(name, &args, false, cancel)
}

fn print_action(action: &Value) {
    if let Some(title) = action["title"].as_str() {
        println!("{title}");
    }
    for key in ["summary", "review_details", "result_message"] {
        if let Some(text) = action[key].as_str().filter(|s| !s.is_empty()) {
            println!("{text}");
        }
    }
    if let Some(preview) = action["metadata_preview"].as_array() {
        for track in preview {
            println!("{}", serde_json::to_string_pretty(track).unwrap());
        }
    }
    if !action["metadata_result"].is_null() {
        println!(
            "{}",
            serde_json::to_string_pretty(&action["metadata_result"]).unwrap()
        );
    }
    if action["cover_preview_base64"]
        .as_str()
        .is_some_and(|s| !s.is_empty())
    {
        println!("封面缩略图：请在 SPW 确认卡片或支持图像的 MCP 客户端审阅。");
    }
    if action["status"] == "pending"
        && let Some(id) = action["id"].as_str()
    {
        println!("确认此预览：aura confirm {id}；取消：aura cancel {id}");
    }
}
fn emit(data: &Value, as_json: bool) -> i32 {
    if as_json {
        println!("{}", serde_json::to_string_pretty(data).unwrap());
    } else {
        if let Some(message) = data["message"]
            .as_str()
            .or(data["text"].as_str())
            .or(data["error"].as_str())
        {
            println!("{message}");
        } else if let Some(tools) = data["tools"].as_array() {
            for tool in tools {
                println!(
                    "- {}：{}",
                    tool["function"]["name"].as_str().unwrap_or(""),
                    tool["function"]["description"].as_str().unwrap_or("")
                );
            }
        } else if data["pending_action"].is_null() {
            println!("{}", serde_json::to_string_pretty(data).unwrap());
        }
        if data["pending_action"].is_object() {
            print_action(&data["pending_action"]);
        }
        if let Some(actions) = data["pending_actions"].as_array() {
            for action in actions {
                print_action(action);
            }
        }
    }
    if data["ok"] == true || data["requires_confirmation"] == true {
        0
    } else {
        1
    }
}

fn main() {
    let cli = Cli::parse();
    if matches!(cli.command, Command::Mcp) {
        std::process::exit(mcp::run());
    }
    let status = match execute(cli.command, &Cancellation::default()) {
        Ok(data) => emit(&data, cli.json),
        Err(message) => {
            if cli.json {
                println!("{}", json!({"ok":false,"error":message}));
            } else {
                eprintln!("错误：{message}");
            }
            2
        }
    };
    std::process::exit(status);
}
