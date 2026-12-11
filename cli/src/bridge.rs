use serde_json::{Value, json};
use std::{
    fs,
    io::{BufRead, BufReader, Read, Write},
    net::{Shutdown, SocketAddr, TcpStream},
    path::PathBuf,
    sync::{
        Mutex, MutexGuard,
        atomic::{AtomicBool, Ordering},
    },
    time::{Duration, Instant},
};

pub type Reply<T> = Result<T, String>;
const MAX_RESPONSE: u64 = 32 * 1024 * 1024;
const INITIAL_BODY_CAPACITY: usize = 64 * 1024;

pub(crate) fn lock_unpoisoned<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner())
}

fn read_bounded_body<R: Read>(reader: R, expected_len: u64) -> Reply<Vec<u8>> {
    if expected_len > MAX_RESPONSE {
        return Err("Bridge 响应超过 32 MiB 上限。".into());
    }
    let initial_cap = usize::try_from(expected_len)
        .unwrap_or(INITIAL_BODY_CAPACITY)
        .min(INITIAL_BODY_CAPACITY);
    let mut bytes = Vec::with_capacity(initial_cap);
    reader
        .take(expected_len)
        .read_to_end(&mut bytes)
        .map_err(|_| "读取 Bridge 响应失败；操作结果待核实。")?;
    if bytes.len() as u64 != expected_len {
        return Err("Bridge 响应被截断；操作结果待核实。".into());
    }
    Ok(bytes)
}

pub fn home() -> Reply<PathBuf> {
    std::env::var_os(if cfg!(windows) { "USERPROFILE" } else { "HOME" })
        .map(PathBuf::from)
        .ok_or_else(|| "无法定位用户目录。".into())
}

// 每次请求重读发现文件，SPW 重启/换端口后无需重启 CLI 或 MCP。
fn connection() -> Reply<(u16, String)> {
    let path = std::env::var_os("AURA_BRIDGE_FILE")
        .map(PathBuf::from)
        .map(Ok)
        .unwrap_or_else(|| home().map(|p| p.join(".spw-ai-assistant/bridge.json")))?;
    let file = fs::File::open(path)
        .map_err(|_| "未找到或无法读取 Aura 连接文件；请启动 SPW 并开启 Agent 接入。")?;
    let mut bytes = Vec::new();
    file.take(16 * 1024 + 1)
        .read_to_end(&mut bytes)
        .map_err(|_| "无法读取 Aura 连接文件。")?;
    if bytes.len() > 16 * 1024 {
        return Err("Aura 连接文件过大。".into());
    }
    let config: Value =
        serde_json::from_slice(&bytes).map_err(|_| "Aura 连接文件不是有效 JSON。")?;
    let host = config["host"].as_str().unwrap_or("127.0.0.1");
    let port = config["port"]
        .as_u64()
        .and_then(|v| u16::try_from(v).ok())
        .filter(|v| *v > 0);
    let token = config["token"]
        .as_str()
        .filter(|s| !s.is_empty() && s.len() <= 1024 && s.bytes().all(|c| c.is_ascii_graphic()));
    if !matches!(host, "127.0.0.1" | "localhost")
        || config["running"] == false
        || port.is_none()
        || token.is_none()
    {
        return Err("Aura 连接配置无效或接口已关闭；仅允许本机回环连接。".into());
    }
    Ok((port.unwrap(), token.unwrap().into()))
}

#[derive(Default)]
pub struct Cancellation {
    cancelled: AtomicBool,
    socket: Mutex<Option<TcpStream>>,
}
impl Cancellation {
    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
        if let Some(socket) = lock_unpoisoned(&self.socket).as_ref() {
            let _ = socket.shutdown(Shutdown::Both);
        }
    }
    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::SeqCst)
    }
    fn attach(&self, socket: &TcpStream) -> Reply<()> {
        let mut slot = lock_unpoisoned(&self.socket);
        if self.is_cancelled() {
            return Err("请求已取消；已提交的宿主操作可能仍在执行，请核实后再操作。".into());
        }
        *slot = Some(socket.try_clone().map_err(|_| "无法登记请求连接。")?);
        Ok(())
    }
}

struct ResponseReader<'a> {
    socket: TcpStream,
    cancel: &'a Cancellation,
    deadline: Instant,
}
impl Read for ResponseReader<'_> {
    fn read(&mut self, bytes: &mut [u8]) -> std::io::Result<usize> {
        loop {
            if self.cancel.is_cancelled() {
                return Err(std::io::ErrorKind::ConnectionAborted.into());
            }
            if Instant::now() >= self.deadline {
                return Err(std::io::ErrorKind::TimedOut.into());
            }
            match self.socket.read(bytes) {
                Err(error)
                    if matches!(
                        error.kind(),
                        std::io::ErrorKind::TimedOut | std::io::ErrorKind::WouldBlock
                    ) =>
                {
                    continue;
                }
                result => return result,
            }
        }
    }
}

// 固定本地 Bridge 协议：HTTP/1.x、Content-Length、Connection: close。
// 不实现通用 HTTP 客户端，因而不走代理、DNS、TLS、重定向或自动重试。
pub fn request(
    method: &str,
    endpoint: &str,
    payload: Option<&Value>,
    timeout: u64,
    cancel: &Cancellation,
) -> Reply<Vec<u8>> {
    let (port, token) = connection()?;
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let mut socket = TcpStream::connect_timeout(&addr, Duration::from_secs(3))
        .map_err(|_| "无法连接 Aura；请检查 SPW 与 Agent 接入开关。")?;
    cancel.attach(&socket)?;
    socket
        .set_read_timeout(Some(Duration::from_millis(200)))
        .map_err(|_| "无法设置连接超时。")?;
    socket
        .set_write_timeout(Some(Duration::from_secs(5)))
        .map_err(|_| "无法设置连接超时。")?;
    let body = payload.map(Value::to_string).unwrap_or_default();
    let header = format!(
        "{method} {endpoint} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nAuthorization: Bearer {token}\r\nAccept: application/json\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    let transfer = || -> Reply<Vec<u8>> {
        socket
            .write_all(header.as_bytes())
            .and_then(|_| socket.write_all(body.as_bytes()))
            .map_err(|_| "请求发送失败；宿主可能已收到操作，请先核实。")?;
        // 限时读取同时检查取消及总 deadline，不只依赖 shutdown 的到达时序。
        let mut reader = BufReader::new(ResponseReader {
            socket,
            cancel,
            deadline: Instant::now() + Duration::from_secs(timeout),
        });
        let mut headers = Vec::new();
        // 用有界读取限制头部，不先 read_line 再检查长度。
        loop {
            let mut line = Vec::new();
            reader
                .by_ref()
                .take((16 * 1024 + 1 - headers.len()) as u64)
                .read_until(b'\n', &mut line)
                .map_err(|_| "读取 Bridge 响应失败；操作结果待核实。")?;
            if line.is_empty() || headers.len() + line.len() > 16 * 1024 {
                return Err("Bridge 响应头不完整或过大。".into());
            }
            let end = line == b"\r\n";
            headers.extend(line);
            if end {
                break;
            }
        }
        let header = std::str::from_utf8(&headers).map_err(|_| "Bridge 响应头格式无效。")?;
        let mut lines = header.split("\r\n");
        let status: u16 = lines
            .next()
            .and_then(|s| s.split_whitespace().nth(1))
            .and_then(|s| s.parse().ok())
            .ok_or("Bridge 响应状态无效。")?;
        if (300..400).contains(&status) {
            return Err("拒绝 Bridge 重定向，未转发凭据。".into());
        }
        let mut length = None;
        for line in lines {
            if let Some((key, value)) = line.split_once(':') {
                if key.eq_ignore_ascii_case("transfer-encoding") {
                    return Err("Bridge 不支持分块响应。".into());
                }
                if key.eq_ignore_ascii_case("content-length") {
                    if length.is_some() {
                        return Err("Bridge 返回重复响应长度。".into());
                    }
                    length = Some(
                        value
                            .trim()
                            .parse::<u64>()
                            .map_err(|_| "Bridge 响应长度无效。")?,
                    );
                }
            }
        }
        let length = length.ok_or("Bridge 响应缺少长度。")?;
        let bytes = read_bounded_body(reader, length)?;
        if status >= 400 {
            let mut data: Value = serde_json::from_slice(&bytes)
                .map_err(|_| format!("Bridge 返回 HTTP {status}，操作结果待核实。"))?;
            if !data.is_object() {
                return Err(format!("Bridge 返回 HTTP {status}。"));
            }
            data["ok"] = json!(false);
            data["http_status"] = json!(status);
            return Ok(data.to_string().into_bytes());
        }
        Ok(bytes)
    };
    let result = transfer();
    *lock_unpoisoned(&cancel.socket) = None;
    if cancel.is_cancelled() {
        Err("请求已取消；已提交的宿主操作可能仍在执行，请核实后再操作。".into())
    } else {
        result
    }
}

pub fn json_request(
    method: &str,
    path: &str,
    body: Option<&Value>,
    timeout: u64,
    cancel: &Cancellation,
) -> Reply<Value> {
    let bytes = request(method, path, body, timeout, cancel)?;
    let data: Value =
        serde_json::from_slice(&bytes).map_err(|_| "Bridge 返回无效 JSON；操作结果待核实。")?;
    if !data.is_object() {
        return Err("Bridge 必须返回 JSON 对象。".into());
    }
    Ok(data)
}

pub fn call(name: &str, args: &Value, confirm: bool, cancel: &Cancellation) -> Reply<Value> {
    if !args.is_object() {
        return Err("工具参数必须是 JSON 对象。".into());
    }
    let result = json_request(
        "POST",
        "/v1/tools/call",
        Some(&json!({"name":name,"arguments":args})),
        60,
        cancel,
    )?;
    if confirm && result["requires_confirmation"] == true {
        let id = result["pending_action"]["id"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or("未返回操作 ID，无法确认；不会重新调用工具。")?;
        return action("confirm", id, cancel);
    }
    Ok(result)
}
pub fn action(kind: &str, id: &str, cancel: &Cancellation) -> Reply<Value> {
    json_request(
        "POST",
        &format!("/v1/actions/{kind}"),
        Some(&json!({"action_id":id})),
        60,
        cancel,
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Cursor;

    #[test]
    fn read_bounded_body_caps_initial_allocation_and_detects_truncation() {
        let truncated = read_bounded_body(Cursor::new(b"short"), MAX_RESPONSE);
        assert!(truncated.is_err());
        assert!(truncated.unwrap_err().contains("截断"));

        let oversized = read_bounded_body(Cursor::new(b""), MAX_RESPONSE + 1);
        assert!(oversized.is_err());
        assert!(oversized.unwrap_err().contains("32 MiB"));

        let payload = vec![b'a'; INITIAL_BODY_CAPACITY + 123];
        let full = read_bounded_body(Cursor::new(payload.clone()), payload.len() as u64).unwrap();
        assert_eq!(full.len(), payload.len());
    }

    #[test]
    fn lock_unpoisoned_recovers_after_panic() {
        let mutex = std::sync::Arc::new(Mutex::new(41u32));
        let cloned = mutex.clone();
        let _ = std::thread::spawn(move || {
            let mut guard = cloned.lock().unwrap();
            *guard = 42;
            panic!("simulate poison");
        })
        .join();
        assert_eq!(*lock_unpoisoned(&mutex), 42);
    }
}
