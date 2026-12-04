use crate::bridge::{self, Cancellation, Reply};
use serde_json::{Value, json};
use std::{
    io::{self, BufRead, Read, Write},
    sync::{Arc, Mutex},
};

const VERSIONS: [&str; 4] = ["2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"];
type Output = Arc<Mutex<io::Stdout>>;
type Active = Arc<Mutex<Vec<(Value, Arc<Cancellation>)>>>;
const MAX_IN_FLIGHT: usize = 4;
fn send(out: &Output, value: Value) {
    let mut out = out.lock().unwrap();
    let _ = writeln!(out, "{value}");
    let _ = out.flush();
}
fn error(out: &Output, id: &Value, code: i32, message: &str) {
    send(
        out,
        json!({"jsonrpc":"2.0","id":id,"error":{"code":code,"message":message}}),
    );
}
fn tools(data: &Value) -> Value {
    let mut tools: Vec<Value>=data["tools"].as_array().into_iter().flatten().filter_map(|item| {
        let f=&item["function"];
        Some(json!({"name":f["name"].as_str()?,"description":f["description"].as_str().unwrap_or(""),
            "inputSchema":f.get("parameters").cloned().unwrap_or(json!({"type":"object","properties":{}}))}))
    }).collect();
    tools.push(json!({"name":"aura_chat","description":"将音乐请求交给 SPW 内置 Aura 对话。",
        "inputSchema":{"type":"object","properties":{"prompt":{"type":"string"}},"required":["prompt"]}}));
    for (name, description) in [
        (
            "aura_confirm_action",
            "用户批准原预览后按 action_id 确认；不得重发原工具代替确认。",
        ),
        ("aura_cancel_action", "取消指定预览，不能撤销已开始的操作。"),
    ] {
        tools.push(json!({"name":name,"description":description,"inputSchema":{"type":"object","properties":{"action_id":{"type":"string"}},"required":["action_id"]}}));
    }
    json!({"tools":tools})
}
fn content(mut data: Value) -> Value {
    let ok = data["ok"] == true || data["requires_confirmation"] == true;
    let mut images = Vec::new();
    fn image(action: &mut Value, images: &mut Vec<Value>) {
        if let Some(fields) = action.as_object_mut()
            && let Some(Value::String(encoded)) = fields.remove("cover_preview_base64")
            && !encoded.is_empty()
        {
            images.push(json!({"type":"image","mimeType":"image/png","data":encoded}));
        }
    }
    if let Some(action) = data.get_mut("pending_action") {
        image(action, &mut images);
    }
    if let Some(actions) = data["pending_actions"].as_array_mut() {
        for action in actions {
            image(action, &mut images);
        }
    }
    let mut blocks = vec![json!({"type":"text","text":data.to_string()})];
    blocks.extend(images);
    json!({"content":blocks,"isError":!ok})
}
fn perform(method: &str, params: &Value, cancel: &Cancellation) -> Reply<Value> {
    if method == "tools/list" {
        let data = bridge::json_request("GET", "/v1/tools", None, 15, cancel)?;
        if data["ok"] != true {
            return Err("无法读取 Aura 工具列表。".into());
        }
        return Ok(tools(&data));
    }
    let name = params["name"].as_str().ok_or("缺少工具名称。")?;
    let mut args = params.get("arguments").cloned().unwrap_or(json!({}));
    let fields = args.as_object_mut().ok_or("工具参数必须是对象。")?;
    fields.remove("confirm");
    let data = match name {
        "aura_chat" => {
            let prompt = args["prompt"]
                .as_str()
                .filter(|p| !p.trim().is_empty())
                .ok_or("缺少 prompt。")?;
            bridge::json_request(
                "POST",
                "/v1/chat",
                Some(&json!({"prompt":prompt})),
                190,
                cancel,
            )?
        }
        "aura_confirm_action" | "aura_cancel_action" => {
            let id = args["action_id"]
                .as_str()
                .filter(|s| !s.is_empty())
                .ok_or("缺少 action_id。")?;
            bridge::action(
                if name == "aura_confirm_action" {
                    "confirm"
                } else {
                    "cancel"
                },
                id,
                cancel,
            )?
        }
        _ => bridge::call(name, &args, false, cancel)?,
    };
    Ok(content(data))
}

pub fn run() -> i32 {
    let out = Arc::new(Mutex::new(io::stdout()));
    let active: Active = Arc::new(Mutex::new(Vec::new()));
    let mut initialized = false;
    let mut ready = false;
    let mut workers: Vec<std::thread::JoinHandle<()>> = Vec::new();
    let mut input = io::stdin().lock();
    loop {
        let mut bytes = Vec::new();
        match input
            .by_ref()
            .take(256 * 1024 + 1)
            .read_until(b'\n', &mut bytes)
        {
            Ok(0) => break,
            Err(_) => break,
            _ => {}
        }
        if bytes.len() > 256 * 1024 {
            error(
                &out,
                &Value::Null,
                -32700,
                "MCP 消息超过 256 KiB，连接关闭。",
            );
            break;
        }
        if bytes.iter().all(u8::is_ascii_whitespace) {
            continue;
        }
        let req: Value = match serde_json::from_slice(&bytes) {
            Ok(v) => v,
            Err(_) => {
                error(&out, &Value::Null, -32700, "无效 JSON。");
                continue;
            }
        };
        let id = req.get("id").cloned().unwrap_or(Value::Null);
        if req["jsonrpc"] != "2.0"
            || !req["method"].is_string()
            || (!id.is_null() && !id.is_string() && !id.is_i64() && !id.is_u64())
        {
            error(&out, &Value::Null, -32600, "无效 JSON-RPC 请求。");
            continue;
        }
        let method = req["method"].as_str().unwrap();
        let params = req.get("params").cloned().unwrap_or(json!({}));
        if !params.is_object() {
            if !id.is_null() {
                error(&out, &id, -32602, "params 必须是对象。");
            }
            continue;
        }
        if id.is_null() {
            if method == "notifications/initialized" && initialized {
                ready = true;
            }
            if method == "notifications/cancelled" {
                let target = active
                    .lock()
                    .unwrap()
                    .iter()
                    .find(|(id, _)| params["requestId"] == *id)
                    .map(|(_, cancel)| cancel.clone());
                if let Some(cancel) = target {
                    cancel.cancel();
                }
            }
            continue;
        }
        if method == "initialize" {
            if initialized {
                error(&out, &id, -32600, "会话已初始化。");
                continue;
            }
            let requested = params["protocolVersion"].as_str().unwrap_or("");
            let version = if VERSIONS.contains(&requested) {
                requested
            } else {
                VERSIONS[0]
            };
            initialized = true;
            send(
                &out,
                json!({"jsonrpc":"2.0","id":id,"result":{"protocolVersion":version,"capabilities":{"tools":{}},
                "serverInfo":{"name":"aura-spw-bridge","version":env!("AURA_VERSION")},
                "instructions":"高风险操作须审阅原预览并按 ID 确认；取消请求仅停止等待，不能撤销宿主操作。"}}),
            );
            continue;
        }
        if method == "ping" {
            send(&out, json!({"jsonrpc":"2.0","id":id,"result":{}}));
            continue;
        }
        if !ready {
            error(
                &out,
                &id,
                -32000,
                "请先完成 initialize / notifications/initialized。",
            );
            continue;
        }
        if !matches!(method, "tools/list" | "tools/call") {
            error(&out, &id, -32601, "不支持此方法。");
            continue;
        }
        workers.retain(|worker| !worker.is_finished());
        let mut slot = active.lock().unwrap();
        if slot.iter().any(|(request_id, _)| *request_id == id) {
            error(&out, &id, -32600, "同一会话不能重复使用正在执行的请求 ID。");
            continue;
        }
        if slot.len() >= MAX_IN_FLIGHT {
            error(
                &out,
                &id,
                -32000,
                "已有 4 个 Bridge 请求正在执行；请等待或取消后再调用。",
            );
            continue;
        }
        let cancel = Arc::new(Cancellation::default());
        slot.push((id.clone(), cancel.clone()));
        drop(slot);
        let (out, active, method) = (out.clone(), active.clone(), method.to_owned());
        workers.push(std::thread::spawn(move || {
            let result = perform(&method, &params, &cancel);

            let result = if cancel.is_cancelled() {
                Err("请求已取消；宿主操作可能仍在执行，请先核实。".into())
            } else {
                result
            };
            match result {
                Ok(value) => send(&out, json!({"jsonrpc":"2.0","id":id,"result":value})),
                Err(message) if method == "tools/call" => send(
                    &out,
                    json!({"jsonrpc":"2.0","id":id,"result":{"content":[{"type":"text","text":message}],"isError":true}}),
                ),
                Err(message) => error(&out, &id, -32000, &message),
            }
            // 响应写出后释放名额，输出背压时也保持工作线程有界。
            active.lock().unwrap().retain(|(request_id, _)| *request_id != id);
        }));
    }
    let cancellations: Vec<_> = active
        .lock()
        .unwrap()
        .iter()
        .map(|(_, cancel)| cancel.clone())
        .collect();
    for cancel in cancellations {
        cancel.cancel();
    }
    for worker in workers {
        let _ = worker.join();
    }
    0
}
