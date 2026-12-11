package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ExecutorService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 面向外部 CLI / MCP 智能体的本地回环 HTTP+JSON Bridge 服务。
 *
 * 严格遵守 SPW 精简 JRE 约束：
 * - 仅使用 `java.base` 的 `java.net.ServerSocket`（不引入 `jdk.httpserver` 或外部 HTTP 库）
 * - 仅绑定 `127.0.0.1`，使用 256-bit 随机 Bearer Token + Host 白名单 + 禁止浏览器 Origin
 * - 启动后将端口与令牌原子写入发现文件，关闭时原子清空运行信息与令牌
 */
internal class LocalBridgeServer(
    private val toolRegistryProvider: () -> AuraToolRegistry,
    private val libraryService: LibraryService,
    private val stateProvider: () -> JSONObject,
    private val chatHandler: (String) -> Result<ChatReply>,
    private val dataDir: Path = LocalDataStore.defaultDataDir(),
    private val bindPort: Int = DEFAULT_PREFERRED_PORT,
    private val maxConnections: Int = 8
) {
    init { require(maxConnections > 0) }
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val coverPreviews = CoverPreviewStore(dataDir.resolve("cover-previews"))
    private val running = AtomicBoolean(false)
    @Volatile private var closed = false
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var acceptThread: Thread? = null
    @Volatile
    private var workerPool: ExecutorService? = null
    @Volatile
    var activePort: Int = 0
        private set
    @Volatile
    var activeToken: String = ""
        private set

    val isRunning: Boolean
        get() = running.get()

    val discoveryFile: Path
        get() = dataDir.resolve(BRIDGE_FILE_NAME)

    fun agentGuideUrl(): String =
        "http://$LOOPBACK_HOST:${if (activePort > 0) activePort else DEFAULT_PREFERRED_PORT}/api/agent-guide"

    fun oneLineAgentPrompt(): String =
        "访问 ${agentGuideUrl()} 并按其中步骤进行"

    @Synchronized
    fun start(): Result<Int> = runCatching {
        check(!closed) { "本次 Aura 接口会话已关闭。" }
        if (running.get() && activePort > 0) {
            return@runCatching activePort
        }
        val loopback = InetAddress.getByName(LOOPBACK_HOST)
        val socket = try {
            ServerSocket(bindPort, 32, loopback)
        } catch (_: Exception) {
            if (bindPort != 0) ServerSocket(0, 32, loopback) else throw IllegalStateException("无法绑定本地回环端口")
        }
        val port = socket.localPort
        val token = generateSecureToken()
        val pool = ThreadPoolExecutor(0, maxConnections, 30, TimeUnit.SECONDS, SynchronousQueue(),
            { r -> Thread(r, "spw-ai-bridge-worker").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())

        serverSocket = socket
        workerPool = pool
        activePort = port
        activeToken = token
        running.set(true)

        writeDiscoveryFile(port, token)

        val thread = Thread({
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (e: Exception) {
                    if (running.get()) {
                        AuraLog.warn("LocalBridgeServer accept 异常", e)
                    }
                    continue
                }
                val rejected = synchronized(this) {
                    if (serverSocket !== socket || !running.get()) {
                        client.close()
                        false
                    } else {
                        clients.add(client)
                        try {
                            pool.execute {
                                try { handleClient(client, port, token) }
                                finally { clients.remove(client) }
                            }
                            false
                        } catch (_: RejectedExecutionException) {
                            true
                        }
                    }
                }
                if (rejected) try {
                    client.use {
                        try { sendJson(it.getOutputStream(), 503, JSONObject().put("ok", false).put("error", "本地接口忙碌，请稍后再试。")) }
                        catch (_: IOException) { }
                    }
                } finally { clients.remove(client) }
            }
        }, "spw-ai-bridge-accept").apply {
            isDaemon = true
            start()
        }
        acceptThread = thread
        port
    }.onFailure {
        stop()
    }

    @Synchronized
    fun close() {
        closed = true
        stop()
    }

    @Synchronized
    fun configure(enabled: Boolean, persist: Boolean): Result<Int> = runCatching {
        check(!closed) { "本次 Aura 接口会话已关闭。" }
        if (persist) saveBridgeEnabled(enabled, dataDir)
        if (enabled) {
            start().getOrThrow()
        } else {
            stop()
            0
        }
    }

    @Synchronized
    fun stop() {
        val ownedToken = activeToken
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { acceptThread?.interrupt() }
        acceptThread = null
        // shutdownNow 不会中止 Socket 读取；主动关闭连接才能释放慢请求。
        clients.forEach { client -> try { client.close() } catch (_: IOException) { } }
        clients.clear()
        runCatching { workerPool?.shutdownNow() }
        workerPool = null
        activePort = 0
        activeToken = ""
        if (ownedToken.isNotEmpty() && Files.exists(discoveryFile)) {
            runCatching {
                synchronized(discoveryLock) {
                    if (LocalDataStore.readJsonObject(discoveryFile)?.optString("token") == ownedToken) {
                        LocalDataStore.writeJsonAtomic(discoveryFile, JSONObject()
                            .put("schemaVersion", 1).put("running", false).put("port", 0).put("token", "").toString(2))
                    }
                }
            }.onFailure { AuraLog.warn("清空 Bridge 发现信息失败", it) }
        }
    }

    private fun writeDiscoveryFile(port: Int, token: String) {
        val obj = JSONObject()
            .put("schemaVersion", 1)
            .put("running", true)
            .put("host", LOOPBACK_HOST)
            .put("port", port)
            .put("token", token)
            .put("pid", ProcessHandle.current().pid())
            .put("version", BuildInfo.VERSION)
            .put("startedAtMs", System.currentTimeMillis())
        synchronized(discoveryLock) { LocalDataStore.writeJsonAtomic(discoveryFile, obj.toString(2)) }
    }

    private fun handleClient(socket: Socket, port: Int, token: String) {
        socket.use { s ->
            try {
                s.soTimeout = SOCKET_READ_TIMEOUT_MS
                val input = BufferedInputStream(s.getInputStream())
                val output = s.getOutputStream()

                val request = parseHttpRequest(input, s)
                if (request == null) {
                    sendJson(output, 400, JSONObject().put("ok", false).put("error", "无效的 HTTP 请求"))
                    return
                }

                // 安全防线 1：拒绝带 Origin 头的浏览器跨站请求
                if (request.headers.containsKey("origin")) {
                    sendJson(output, 403, JSONObject().put("ok", false).put("error", "禁止浏览器跨站访问本地 Bridge"))
                    return
                }

                // 安全防线 2：严格校验 Host 白名单（防 DNS Rebinding）
                val hostHeader = request.headers["host"].orEmpty().trim().lowercase()
                if (!isAllowedHostHeader(hostHeader, port)) {
                    sendJson(output, 403, JSONObject().put("ok", false).put("error", "非法的 Host 请求头"))
                    return
                }

                val path = request.path.substringBefore('?')

                // 免令牌静态引导端点（严格只读、绝不泄露 token，仅用于外部 Agent 自助安装 CLI 与 Skill）
                if (request.method == "GET") {
                    when (path) {
                        "/api/agent-guide" -> {
                            sendText(output, 200, "text/markdown; charset=utf-8", buildAgentGuideMarkdown(activePort))
                            return
                        }

                        "/api/skill/SKILL.md" -> {
                            sendText(output, 200, "text/markdown; charset=utf-8", buildAgentSkillMarkdown())
                            return
                        }

                        "/api/cli/aura.exe" -> {
                            val bytes = LocalBridgeServer::class.java.getResourceAsStream("/cli/aura.exe")?.use { it.readBytes() }
                            if (bytes == null) sendJson(output, 404, JSONObject().put("ok", false).put("error", "此开发构建未附带原生 CLI，请使用完整发布包。"))
                            else sendBytes(output, 200, "application/octet-stream", bytes)
                            return
                        }

                        "/api/cli/LICENSE", "/api/cli/LICENSE-APACHE-2.0", "/api/cli/THIRD_PARTY_NOTICES.md", "/api/cli/RUNTIME-NOTICES.html" -> {
                            val name = path.substringAfterLast('/')
                            val resource = if (name == "RUNTIME-NOTICES.html") "/cli/$name" else "/META-INF/$name"
                            val text = loadBundledResource(resource)
                            if (text == null) sendJson(output, 404, JSONObject().put("ok", false).put("error", "此开发构建缺少许可资源。"))
                            else sendText(output, 200, "text/plain; charset=utf-8", text)
                            return
                        }

                        "/api/cli/aura.py" -> {
                            val script = loadBundledResource("/cli/aura.py")
                            if (script != null) {
                                sendText(output, 200, "text/x-python; charset=utf-8", script)
                            } else {
                                sendJson(output, 404, JSONObject().put("ok", false).put("error", "内置 aura.py 资源不可用"))
                            }
                            return
                        }

                        "/api/cli/aura.cmd" -> {
                            val script = loadBundledResource("/cli/aura.cmd")
                            if (script != null) {
                                sendText(output, 200, "text/plain; charset=utf-8", script)
                            } else {
                                sendJson(output, 404, JSONObject().put("ok", false).put("error", "内置 aura.cmd 资源不可用"))
                            }
                            return
                        }
                    }
                }

                // 安全防线 3：所有 /v1/* 控制与查询端点必须常量时间校验 Bearer Token
                val authHeader = request.headers["authorization"].orEmpty().trim()
                if (!isAuthorized(authHeader, token)) {
                    sendJson(output, 401, JSONObject().put("ok", false).put("error", "未授权：缺少或无效的 Bearer Token"))
                    return
                }

                when {
                    request.method == "GET" && path == "/v1/health" -> {
                        val state = stateProvider()
                        sendJson(
                            output,
                            200,
                            JSONObject()
                                .put("ok", true)
                                .put("version", BuildInfo.VERSION)
                                .put("pid", ProcessHandle.current().pid())
                                .put("port", activePort)
                                .put("trackCount", state.optInt("trackCount", 0))
                                .put("isBusy", state.optBoolean("isBusy", false))
                        )
                    }

                    request.method == "GET" && path == "/v1/state" -> {
                        val payload = stateProvider()
                        payload.put("ok", true)
                        sendJson(output, 200, payload)
                    }

                    request.method == "GET" && path == "/v1/tools" -> {
                        val tools = toolRegistryProvider().buildChatCompletionToolsSchema()
                        sendJson(
                            output,
                            200,
                            JSONObject()
                                .put("ok", true)
                                .put("count", tools.length())
                                .put("tools", tools)
                        )
                    }

                    request.method == "POST" && path == "/v1/tools/call" -> {
                        val body = parseJsonBody(request.body)
                            ?: return sendJson(output, 400, JSONObject().put("ok", false).put("error", "请求体必须是合法 JSON"))
                        val toolName = body.optString("name", "").trim()
                        if (toolName.isBlank()) {
                            return sendJson(output, 400, JSONObject().put("ok", false).put("error", "缺少必填字段 name"))
                        }
                        val args = if (body.has("arguments")) body.optJSONObject("arguments")
                            ?: return sendJson(output, 400, JSONObject().put("ok", false).put("error", "arguments 必须是 JSON 对象"))
                        else JSONObject()
                        // 旧 confirm 字段仅在 HTTP 边界兼容忽略，确认必须提交 action_id。
                        if (AuraToolSchemas.requiresLibrary(toolName, args)) try {
                            libraryService.ensureLoaded()
                        } catch (error: Exception) {
                            AuraLog.warn("Bridge 初始化曲库失败（${error.javaClass.simpleName}）")
                            return sendJson(output, 503, JSONObject().put("ok", false).put("error", "曲库加载失败，未执行工具；请检查曲库权限与播放器状态。"))
                        }

                        val result = toolRegistryProvider().executeDirect(name = toolName, args = args)
                        val resp = toolResultToJson(result).put("tool", toolName)
                        val statusCode = if (result.ok || result.requiresConfirmation) 200 else 422
                        sendJson(output, statusCode, resp)
                    }

                    request.method == "POST" && path in setOf("/v1/actions/confirm", "/v1/actions/cancel") -> {
                        val body = parseJsonBody(request.body)
                        val actionId = body?.optString("action_id", "").orEmpty().trim()
                        if (actionId.isBlank()) {
                            return sendJson(output, 400, JSONObject().put("ok", false).put("error", "缺少 action_id"))
                        }
                        val registry = toolRegistryProvider()
                        val result = if (path.endsWith("/confirm")) registry.confirmAction(actionId) else {
                            val action = registry.cancelAction(actionId)
                            DirectToolResult(action?.status == PendingHostActionStatus.CANCELLED,
                                action?.resultMessage ?: "操作已失效，请重新生成。", pendingAction = action)
                        }
                        sendJson(output, 200, toolResultToJson(result))
                    }

                    request.method == "POST" && path == "/v1/chat" -> {
                        val body = parseJsonBody(request.body)
                            ?: return sendJson(output, 400, JSONObject().put("ok", false).put("error", "请求体必须是合法 JSON"))
                        val prompt = body.optString("prompt", "").trim()
                        if (prompt.isBlank()) {
                            return sendJson(output, 400, JSONObject().put("ok", false).put("error", "缺少必填字段 prompt"))
                        }
                        chatHandler(prompt).fold(
                            onSuccess = { reply ->
                                val resp = JSONObject()
                                    .put("ok", true)
                                    .put("text", reply.text)
                                    .put("reasoning", reply.reasoning)
                                reply.proposal?.let { resp.put("proposal", proposalToJson(it)) }
                                if (reply.pendingActions.isNotEmpty()) {
                                    val arr = JSONArray()
                                    reply.pendingActions.forEach { act ->
                                        arr.put(
                                            JSONObject()
                                                .put("id", act.id)
                                                .put("tool", act.toolName)
                                                .put("title", act.title)
                                                .put("summary", act.summary)
                                                .put("status", act.status.name.lowercase()).put("result_message", act.resultMessage)
                                                .put("review_details", act.reviewDetails).put("cover_preview_base64", coverPreview(act))
                                                .put("metadata_preview", metadataPreviewJson(act.metadataPreview))
                                                .put("metadata_result", act.metadataResult?.let(::metadataResultJson))
                                        )
                                    }
                                    resp.put("pending_actions", arr)
                                }
                                sendJson(output, 200, resp)
                            },
                            onFailure = { err ->
                                sendJson(
                                    output,
                                    500,
                                    JSONObject()
                                        .put("ok", false)
                                        .put("error", err.message ?: err.javaClass.simpleName)
                                )
                            }
                        )
                    }

                    else -> {
                        sendJson(output, 404, JSONObject().put("ok", false).put("error", "未知端点：${request.method} $path"))
                    }
                }
            } catch (_: SocketException) {
                // 对端断开及 stop 主动关闭连接均不等于业务失败，不自动重放请求。
            } catch (_: java.net.SocketTimeoutException) {
                // 请求读取期限已到，释放连接而不继续等待。
            } catch (error: Exception) {
                if (error is InterruptedException) Thread.currentThread().interrupt()
                AuraLog.warn("Bridge 请求未完成（${error.javaClass.simpleName}）")
                try { sendJson(s.getOutputStream(), 500, JSONObject().put("ok", false).put("error", "请求未完成，操作结果需核实；请勿自动重试变更。")) }
                catch (_: IOException) { }
            }
        }
    }

    private data class ParsedHttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    private fun parseHttpRequest(input: BufferedInputStream, socket: Socket): ParsedHttpRequest? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SOCKET_READ_TIMEOUT_MS.toLong())
        fun prepareRead() {
            val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (remaining <= 0) throw java.net.SocketTimeoutException()
            socket.soTimeout = remaining.coerceAtLeast(1).toInt()
        }
        val headerBuf = ByteArrayOutputStream()
        var matched = 0
        while (headerBuf.size() < MAX_HEADER_BYTES) {
            prepareRead()
            val b = input.read()
            if (b == -1) return null
            headerBuf.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                else -> 0
            }
            if (matched == 4) break
        }
        if (matched != 4) return null

        val headerText = headerBuf.toString(StandardCharsets.UTF_8)
        val lines = headerText.split("\r\n")
        if (lines.isEmpty()) return null
        val reqParts = lines[0].trim().split(' ')
        if (reqParts.size != 3 || reqParts[2] !in setOf("HTTP/1.0", "HTTP/1.1")) return null
        val method = reqParts[0].uppercase()
        val path = reqParts[1]

        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isBlank()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim().lowercase()
                val value = line.substring(colon + 1).trim()
                if (headers.containsKey(key)) return null
                headers[key] = value
            }
        }

        if (headers.containsKey("transfer-encoding")) return null
        val contentLength = if (headers.containsKey("content-length")) headers.getValue("content-length").toIntOrNull() ?: return null else 0
        if (contentLength !in 0..MAX_BODY_BYTES) return null

        val bodyBytes = ByteArray(contentLength)
        var readTotal = 0
        while (readTotal < contentLength) {
            prepareRead()
            val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
            if (n == -1) return null
            readTotal += n
        }
        val body = String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8)
        return ParsedHttpRequest(method, path, headers, body)
    }

    private fun parseJsonBody(body: String): JSONObject? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return JSONObject()
        return try { JSONObject(trimmed) } catch (_: org.json.JSONException) { null }
    }

    private fun toolResultToJson(result: DirectToolResult): JSONObject = JSONObject()
        .put("ok", result.ok)
        .put("message", result.message)
        .put("requires_confirmation", result.requiresConfirmation)
        .put("outcome_unknown", result.outcomeUnknown)
        .also { response ->
            result.timerTasks?.let { tasks ->
                response.put("tasks", JSONArray(tasks.map { task -> JSONObject()
                    .put("id", task.id).put("title", task.title).put("status", task.status)
                    .put("remaining_seconds", task.remainingSeconds).put("result_message", task.resultMessage) }))
            }
            result.pendingAction?.let { action ->
                response.put("pending_action", JSONObject()
                    .put("id", action.id).put("tool", action.toolName).put("title", action.title)
                    .put("summary", action.summary).put("status", action.status.name.lowercase())
                    .put("review_details", action.reviewDetails).put("cover_preview_base64", coverPreview(action))
                    .put("metadata_preview", metadataPreviewJson(action.metadataPreview))
                    .put("metadata_result", action.metadataResult?.let(::metadataResultJson))
                    .put("result_message", action.resultMessage)
                    .put("hint", if (action.status == PendingHostActionStatus.PENDING)
                        "核对预览后，将 action_id 提交到 /v1/actions/confirm；重复提交不会重复执行。"
                        else "这是操作展示记录，当前无需确认；仅预览卡片不包含执行权限。"))
            }
            result.proposal?.let { response.put("proposal", proposalToJson(it)) }
        }

    private fun coverPreview(action: PendingHostAction): String =
        action.coverPreview.ifEmpty { coverPreviews.load(action.coverPreviewReference) }

    private fun proposalToJson(p: PlaylistProposal): JSONObject {
        val arr = JSONArray()
        p.tracks.forEach { t ->
            arr.put(
                JSONObject()
                    .put("index", t.index)
                    .put("id", t.item.id)
                    .put("title", t.item.title)
                    .put("artist", t.item.artist)
                    .put("album", t.item.album)
            )
        }
        return JSONObject()
            .put("title", p.title)
            .put("description", p.description)
            .put("tracks", arr)
    }

    private fun sendJson(output: OutputStream, status: Int, payload: JSONObject) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            422 -> "Unprocessable Entity"
            else -> "Internal Server Error"
        }
        val bytes = payload.toString().toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        output.write(headers)
        output.write(bytes)
        output.flush()
    }

    private fun sendText(output: OutputStream, status: Int, contentType: String, body: String) {
        sendBytes(output, status, contentType, body.toByteArray(StandardCharsets.UTF_8))
    }

    private fun sendBytes(output: OutputStream, status: Int, contentType: String, bytes: ByteArray) {
        val reason = when (status) {
            200 -> "OK"
            404 -> "Not Found"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        output.write(headers)
        output.write(bytes)
        output.flush()
    }

    private fun loadBundledResource(resourcePath: String): String? {
        return runCatching {
            LocalBridgeServer::class.java.getResourceAsStream(resourcePath)
                ?.bufferedReader(StandardCharsets.UTF_8)
                ?.use { it.readText() }
        }.getOrNull()
    }

    private fun buildAgentGuideMarkdown(port: Int): String {
        val base = "http://$LOOPBACK_HOST:$port"
        val binDir = dataDir.resolve("bin").toString()
        val auraExe = dataDir.resolve("bin").resolve("aura.exe").toString()
        val auraCmd = dataDir.resolve("bin").resolve("aura.cmd").toString()
        return """
# Aura（Salt Player for Windows）外部 Agent 接入引导

你是运行在用户本机的 AI Agent。请按以下 3 步自动安装 **Aura CLI** 与 **aura-spw Skill**（全程无需向用户索要 token，CLI 会自动读取本机 `~/.spw-ai-assistant/bridge.json`）：

## 第 1 步：下载并安装 Aura CLI 到本机用户目录
在终端执行（Windows PowerShell）：
```powershell
New-Item -ItemType Directory -Force -Path "$binDir" | Out-Null
Invoke-RestMethod -Uri "$base/api/cli/aura.exe" -OutFile "$auraExe"
Invoke-RestMethod -Uri "$base/api/cli/aura.cmd" -OutFile "$auraCmd"
Invoke-RestMethod -Uri "$base/api/cli/LICENSE" -OutFile "$binDir/LICENSE"
Invoke-RestMethod -Uri "$base/api/cli/LICENSE-APACHE-2.0" -OutFile "$binDir/LICENSE-APACHE-2.0"
Invoke-RestMethod -Uri "$base/api/cli/THIRD_PARTY_NOTICES.md" -OutFile "$binDir/THIRD_PARTY_NOTICES.md"
Invoke-RestMethod -Uri "$base/api/cli/RUNTIME-NOTICES.html" -OutFile "$binDir/RUNTIME-NOTICES.html"
```

此客户端为 Rust 原生可执行文件，无需安装 Python 或 Rust 运行时。

## 第 2 步：自动安装 Aura Agent Skill（SKILL.md）
运行以下命令，自动将 `aura-spw` Skill 安装到本机检测到的 Agent skills 目录（`~/.claude/skills/`、`~/.codex/skills/`、`~/.agents/skills/`、`~/.cursor/skills/` 及 `~/.spw-ai-assistant/skill/`）：
```powershell
& "$auraExe" install-skill
```
如果你的客户端使用自定义 skills 路径，也可以加 `--target "<路径>/SKILL.md"`，或者直接读取 `$base/api/skill/SKILL.md` 并保存到你的 skills 目录。

### （可选）如果你的客户端支持原生 MCP（如 Claude Code / Codex）
也可以顺便把 `aura` 注册为 stdio MCP 服务器：
- Claude Code: `claude mcp add aura -- "$auraExe" mcp`
- Codex (`~/.codex/config.toml`):
  ```toml
  [mcp_servers.aura]
  command = "${auraExe.replace('\\', '/')}"
  args = ["mcp"]
  ```

## 第 3 步：验证连接并向用户汇报
执行：
```powershell
& "$auraExe" --json status
```
若返回 `"ok": true`，说明接入完成！请简洁告知用户已安装好 Aura CLI 与 Skill，并汇报当前播放状态或曲库曲目数。
**安全提醒**：绝对不要读取或打印 `~/.spw-ai-assistant/bridge.json` 中的 `token` 到对话中。
        """.trimIndent()
    }

    private fun buildAgentSkillMarkdown(): String {
        val auraExe = dataDir.resolve("bin").resolve("aura.exe").toString()
        return """
---
name: aura-spw
description: Control Salt Player for Windows (SPW) via the local Aura plugin CLI/MCP bridge: inspect current track & lyrics, playback queue, listening stats, search/sample local library, control playback (play/pause/next/prev/seek/volume/speed/mode), edit playback queue, manage native SPW playlists, toggle favorites, or delegate natural-language music requests to Aura.
---

# Aura (Salt Player for Windows) CLI Skill

## CLI 路径
- 主命令：`"$auraExe"`（或直接运行同目录的 `aura.cmd`）
- 认证方式：自动读取本机 `~/.spw-ai-assistant/bridge.json`，**切勿在对话中读取、打印或泄露 token**。
- 建议始终加 `--json` 获取结构化输出。

## 常用快捷命令
- 查看状态与当前播放：`& "$auraExe" --json status`
- 列出全部可用工具与完整参数 Schema：`& "$auraExe" --json tools`
- 播控：`play` / `pause` / `toggle` / `next` / `prev` / `stop` / `volume <0~1>` / `speed <0.5~2>` / `mode <circle|random|repeat_one|circle_end>` / `seek <秒>`
- 检索曲库：`& "$auraExe" --json search "关键词" [--artist 歌手] [--genre 曲风] [--favorites] [--limit 30]`
- 文件夹与曲库扫描：
  - 查看曲库根文件夹与子目录树：`& "$auraExe" --json folders [--parent 路径] [--depth 3]`
  - 查看指定文件夹下的歌曲与 `#编号`：`& "$auraExe" --json folder-tracks "<路径或目录名>" [--no-recursive]`
  - 添加文件夹到音乐库：`& "$auraExe" --json add-folder "<本机目录路径>"`
  - 刷新/重建/定点扫描：`& "$auraExe" --json scan [--mode refresh|rebuild|paths] [--reread] [路径...]`
  - 按子文件夹批量建歌单：`& "$auraExe" --json call create_playlists_by_subfolders '{"parent_folder":"<父目录>","dry_run":false}'`
- 查看队列 / 歌单 / 听歌统计：
  - `& "$auraExe" --json queue`
  - `& "$auraExe" --json playlists`
  - `& "$auraExe" --json stats --mode <overview|most_played|recently_played|neglected|forgotten_favorites|recently_added>`
- 通用工具调用：`& "$auraExe" --json call <tool_name> '<JSON参数>' [--yes]`
- 委派给 SPW 内置 Aura 对话：`& "$auraExe" --json chat "<自然语言请求>"`

## 重要规则
1. **严禁编造曲库 `#编号` 或 `playlist_id`**：执行播放、改队列、建/改/删歌单、收藏操作前，必须先通过 `search` / `folder-tracks` / `queue` / `playlists` / `stats` / `get_playlist_tracks` 拿到真实编号或 ID。
2. **高风险操作必须先征得用户同意**：
   - `delete_playlist`（删除原生歌单）
   - `edit_playback_queue` 中 `action="clear"`（清空播放队列）
   - `modify_playlist` 中 `action="remove_tracks"`（从原生歌单移出曲目）
   - `remove_library_folder`（从音乐库移除文件夹，不删本地文件）
   - `set_track_favorite` 批量取消收藏 ≥3 首
   - `remove_library_tracks` / `trash_track_files` / `organize_track_files`（移出曲库、回收或整理文件）
   - `manage_playlist_content`（原生歌单导入、合并、去重）与 `track_cover` 的 write（写封面）
   - `edit_track_metadata`（按逐首改前/改后预览写入音频文件；未提供字段及封面保留）
   服务端返回 `requires_confirmation: true`、影响摘要和 `pending_action.id`；**用户批准这份预览后，调用 `& "$auraExe" --json confirm <id>`（MCP 用 `aura_confirm_action`），放弃用 `cancel <id>`。不得重新执行原命令代替确认，也不得用布尔 `confirm=true` 绕过。**
3. **元数据编辑先读取再预览**：用 `get_track_metadata` 的 `track_indices` 读取真实文件标签，`edit_track_metadata` 接受 `edits=[{"track_index":真实编号,"fields":{"album":"用户指定专辑名"}}]`。每次最多 20 首，可逐首指定不同字段；字段缺省不变，空字符串清空，禁止 null。首版只支持本地 FLAC、MP3、M4A/MP4、OGG Vorbis，不支持远程和 CUE 虚拟音轨。文件变化使预览失效；批量失败会停止后续文件，不提供跨文件回滚；结果未知先重新读取核实，禁止自动重试。直接工具调用不要求配置 Aura 内部模型，MCP 自动复用同一 schema 和确认机制。
4. **原生流派与在线候选**：先用 `get_metadata_genres` 查询目录，genre 只能选择其 value，多个值用 / 分隔，不自创翻译或根据歌曲语言猜测。`search_metadata_candidates` 接受一个 `track_indices` 编号及可选 `sources=["itunes","netease"]`，将歌曲标题/艺术家发送给所选服务。它只查询并返回来源、源内 ID 和匹配差异，不改文件、不保证候选准确。核对版本、歌手、专辑与时长后，只把用户要求且有依据的字段交给编辑工具；不拼合不同版本、不推断缺失字段，不因服务失败自动重试或改写。
        """.trimIndent()
    }

    companion object {
        // 启停锁属于实例；发现文件的 token 比较与撤销还必须和新实例的发布互斥。
        private val discoveryLock = Any()
        const val LOOPBACK_HOST = "127.0.0.1"
        const val DEFAULT_PREFERRED_PORT = 18421
        const val BRIDGE_FILE_NAME = "bridge.json"
        const val BRIDGE_SETTINGS_FILE_NAME = "bridge_settings.json"

        fun loadBridgeEnabled(dataDir: Path = LocalDataStore.defaultDataDir()): Boolean {
            val obj = LocalDataStore.readJsonObject(dataDir.resolve(BRIDGE_SETTINGS_FILE_NAME)) ?: return false
            return obj.optBoolean("enabled", false)
        }

        fun saveBridgeEnabled(enabled: Boolean, dataDir: Path = LocalDataStore.defaultDataDir()) {
            val obj = JSONObject()
                .put("schemaVersion", 1)
                .put("enabled", enabled)
                .put("updatedAtMs", System.currentTimeMillis())
            LocalDataStore.writeJsonAtomic(dataDir.resolve(BRIDGE_SETTINGS_FILE_NAME), obj.toString(2))
        }
        private const val SOCKET_READ_TIMEOUT_MS = 15_000
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 256 * 1024

        internal fun generateSecureToken(): String {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        internal fun isAllowedHostHeader(hostHeader: String, port: Int): Boolean {
            if (hostHeader.isBlank()) return false
            return hostHeader == "127.0.0.1" ||
                hostHeader == "127.0.0.1:$port" ||
                hostHeader == "localhost" ||
                hostHeader == "localhost:$port"
        }

        internal fun isAuthorized(authHeader: String, expectedToken: String): Boolean {
            if (expectedToken.isBlank()) return false
            if (!authHeader.startsWith("Bearer ", ignoreCase = true)) return false
            val provided = authHeader.substring(7).trim()
            return MessageDigest.isEqual(
                provided.toByteArray(StandardCharsets.UTF_8),
                expectedToken.toByteArray(StandardCharsets.UTF_8)
            )
        }
    }
}
