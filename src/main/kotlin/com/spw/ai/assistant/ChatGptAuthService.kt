package com.spw.ai.assistant

import org.json.JSONObject
import java.awt.Desktop
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class ChatGptAuthState(
    val extAgentHostId: String,
    val clientId: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val idToken: String = "",
    val expiresAtEpochSec: Long = 0L,
    val accountEmail: String = "",
    val accountName: String = ""
) {
    fun isSignedIn(): Boolean = accessToken.isNotBlank() || refreshToken.isNotBlank()

    fun displayAccount(): String = when {
        accountEmail.isNotBlank() && accountName.isNotBlank() && accountName != accountEmail ->
            "$accountName ($accountEmail)"
        accountEmail.isNotBlank() -> accountEmail
        accountName.isNotBlank() -> accountName
        isSignedIn() -> "已授权 ChatGPT 账号"
        else -> "未登录"
    }
}

/**
 * OpenAI Sign in with ChatGPT (SIWC) 开源本地应用 OAuth 2.0 + PKCE 认证服务。
 *
 * 严格遵循官方文档：https://developers.openai.com/siwc/token-sharing-open-source
 * - 纯 `java.base` `ServerSocket` 实现本地回环回调监听（不依赖 SPW 精简运行时未打包的 `jdk.httpserver` 模块）
 * - 首次登录使用 `client_id=dynamic_agent_client` + 持久化 `ext_agent_host_id`（`urn:uuid:...`）
 * - 回调返回签发的 `client_id`（`oaiapp_...`）后持久化复用，用于后续刷新与重授权
 * - 请求 `openid profile email offline_access resource.invoke chatgpt.tokens.use.direct`
 * - 支持自动刷新单次轮换 `refresh_token`（`resource=https://api.openai.com/v1`，刷新时不携带 `scope`）
 */
class ChatGptAuthService(
    private val baseDir: Path = LocalDataStore.defaultDataDir(),
    fileAccess: JsonFileAccess = NioJsonFileAccess
) {
    private val authFile: Path = baseDir.resolve("chatgpt_auth.json")
    private val authDocument = VersionedJsonDocument(authFile, SCHEMA_VERSION, fileAccess) { value ->
        val fields = listOf("extAgentHostId", "clientId", "accessToken", "refreshToken", "idToken", "accountEmail", "accountName")
        fields.any(value::has) && fields.all { !value.has(it) || value.opt(it) is String } &&
            (!value.has("expiresAtEpochSec") || value.opt("expiresAtEpochSec") is Number)
    }

    fun storageWarning(): String? = authDocument.warning()
    private val activeServerSocket = AtomicReference<ServerSocket?>(null)
    private val cancelled = AtomicBoolean(false)
    private val secureRandom = SecureRandom()

    @Volatile
    private var cachedState: ChatGptAuthState? = null

    @Synchronized
    fun loadState(): ChatGptAuthState {
        cachedState?.let { return it }
        val loaded = readFromDisk()
        cachedState = loaded
        return loaded
    }

    @Synchronized
    fun saveState(state: ChatGptAuthState): ChatGptAuthState {
        // 轮换令牌可能只能签发一次；保留可用内存副本，同时将落盘失败交给调用方处理。
        cachedState = state
        writeToDisk(state)
        return state
    }

    @Synchronized
    fun signOut(resetClientRegistration: Boolean = false, isCancelled: () -> Boolean = { false }): ChatGptAuthState {
        if (isCancelled()) throw InterruptedException("账号操作已取消")
        cancelPendingSignIn()
        val current = loadState()
        val cleared = current.copy(
            clientId = if (resetClientRegistration) "" else current.clientId,
            accessToken = "",
            refreshToken = "",
            idToken = "",
            expiresAtEpochSec = 0L,
            accountEmail = "",
            accountName = ""
        )
        return saveState(cleared)
    }

    fun cancelPendingSignIn() {
        cancelled.set(true)
        activeServerSocket.getAndSet(null)?.let(::closeCallbackSocket)
    }

    /**
     * 启动纯 `java.net.ServerSocket` 本地回环监听并打开系统浏览器完成 Sign in with ChatGPT 授权。
     * 必须在后台工作线程调用。
     */
    fun signInInteractive(
        onStatus: (String) -> Unit = {},
        timeoutSeconds: Long = 180L,
        isCancelled: () -> Boolean = { false }
    ): ChatGptAuthState {
        if (isCancelled()) throw InterruptedException("登录已取消")

        val current = loadState()
        val codeVerifier = generateRandomBase64Url(48)
        val codeChallenge = computeS256Challenge(codeVerifier)
        val expectedState = generateRandomBase64Url(24)
        val nonce = generateRandomBase64Url(24)

        val serverSocket = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
        val port = serverSocket.localPort
        val redirectUri = "http://127.0.0.1:$port/callback"
        synchronized(this) {
            if (isCancelled()) {
                closeCallbackSocket(serverSocket)
                throw InterruptedException("登录已取消")
            }
            activeServerSocket.getAndSet(serverSocket)?.let(::closeCallbackSocket)
            cancelled.set(false)
        }
        fun checkCurrentAttempt() {
            if (isCancelled() || activeServerSocket.get() !== serverSocket || Thread.currentThread().isInterrupted) {
                throw InterruptedException("登录已取消")
            }
        }

        val authUrl = buildAuthorizeUrl(
            existingClientId = current.clientId,
            extAgentHostId = current.extAgentHostId,
            redirectUri = redirectUri,
            state = expectedState,
            nonce = nonce,
            codeChallenge = codeChallenge
        )

        try {
            checkCurrentAttempt()
            onStatus("正在打开浏览器进行 ChatGPT 授权...")
            if (!openSystemBrowser(authUrl)) {
                throw IllegalStateException("无法自动打开系统浏览器，请检查 Windows 默认浏览器设置")
            }

            onStatus("请在浏览器中完成 ChatGPT 登录与授权...")
            val payload = awaitLoopbackCallback(
                serverSocket = serverSocket,
                expectedState = expectedState,
                timeoutMillis = timeoutSeconds * 1000L,
                isCancelled = { isCancelled() || activeServerSocket.get() !== serverSocket }
            )

            checkCurrentAttempt()
            onStatus("正在换取 ChatGPT 访问令牌...")
            val effectiveClientId = payload.clientId.ifBlank { current.clientId }
            if (effectiveClientId.isBlank() || effectiveClientId == DYNAMIC_CLIENT_ID) {
                throw IllegalStateException("OpenAI 回调未返回有效的 issued_client_id，请重试授权。")
            }
            val tokenJson = exchangeAuthorizationCode(
                clientId = effectiveClientId,
                code = payload.code,
                redirectUri = redirectUri,
                codeVerifier = codeVerifier
            )

            // 仅在令牌换取成功后持久化 issued client_id 与令牌，避免半注册状态污染本地配置
            val updated = mergeTokenResponse(
                base = current,
                fallbackClientId = effectiveClientId,
                tokenJson = tokenJson
            )
            return synchronized(this) {
                checkCurrentAttempt()
                saveState(updated)
            }
        } finally {
            activeServerSocket.compareAndSet(serverSocket, null)
            closeCallbackSocket(serverSocket)
        }
    }

    private fun closeCallbackSocket(socket: ServerSocket) {
        try {
            socket.close()
        } catch (error: IOException) {
            AuraLog.warn("关闭授权回调监听失败（${error.javaClass.simpleName}）")
        }
    }

    internal fun awaitLoopbackCallback(
        serverSocket: ServerSocket,
        expectedState: String,
        timeoutMillis: Long,
        isCancelled: () -> Boolean = { false }
    ): CallbackPayload {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (true) {
            if (cancelled.get() || isCancelled()) {
                throw IllegalStateException("登录已取消")
            }
            val remaining = deadline - System.currentTimeMillis()
            check(remaining > 0) { "等待浏览器授权超时，请重试" }
            serverSocket.soTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val socket: Socket = try {
                serverSocket.accept()
            } catch (_: SocketTimeoutException) {
                throw IllegalStateException("等待浏览器授权超时（${timeoutMillis / 1000L} 秒），请重试")
            } catch (e: SocketException) {
                if (cancelled.get() || isCancelled()) throw IllegalStateException("登录已取消")
                throw IllegalStateException("本地回调监听已中断：${e.message ?: e.javaClass.simpleName}", e)
            }

            socket.use { client ->
                client.soTimeout = minOf(10_000L, remaining).toInt()
                val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
                val requestLine = reader.readLine().orEmpty()
                // 读完请求头，避免浏览器因连接提前关闭出现重置提示
                while (true) {
                    val headerLine = reader.readLine() ?: break
                    if (headerLine.isEmpty()) break
                }

                val requestParts = requestLine.split(' ')
                val method = requestParts.getOrNull(0).orEmpty()
                val target = requestParts.getOrNull(1).orEmpty()
                val path = target.substringBefore('?')
                if (!method.equals("GET", ignoreCase = true) || path != "/callback") {
                    writeHttpResponse(client, 204, "No Content", "")
                    continue
                }

                val rawQuery = target.substringAfter('?', "")
                val query = parseQueryParams(rawQuery)
                val returnedState = query["state"].orEmpty()
                val err = query["error"].orEmpty()
                val errDesc = query["error_description"].orEmpty()
                val code = query["code"].orEmpty()
                val issuedClientId = extractIssuedClientId(query)
                val grantedScope = query["scope"].orEmpty().trim()

                if (returnedState != expectedState) {
                    writeHttpResponse(client, 400, "Bad Request", buildBrowserHtml(false, "安全校验失败", "请返回原授权页面继续登录。"))
                    continue
                }
                when {
                    err.isNotBlank() -> {
                        val msg = if (errDesc.isNotBlank()) "$err: $errDesc" else err
                        writeHttpResponse(client, 400, "Bad Request", buildBrowserHtml(false, "授权未完成", msg))
                        throw IllegalStateException("ChatGPT 授权未完成，请返回授权页面检查后重试。")
                    }
                    code.isBlank() -> {
                        writeHttpResponse(client, 400, "Bad Request", buildBrowserHtml(false, "授权参数缺失", "未收到授权码，请重试。"))
                        throw IllegalStateException("授权回调缺少 code 参数")
                    }
                    grantedScope.isNotBlank() && !hasDirectPlanUsageScope(grantedScope) -> {
                        val msg = "当前 ChatGPT 账号未获得订阅额度权限（需要 ChatGPT Plus / Pro 订阅，或在授权页勾选允许使用订阅额度）。"
                        writeHttpResponse(client, 400, "Bad Request", buildBrowserHtml(false, "未获得订阅额度权限", msg))
                        throw IllegalStateException(msg)
                    }
                    else -> {
                        writeHttpResponse(
                            client,
                            200,
                            "OK",
                            buildBrowserHtml(true, "Aura 授权成功", "已成功连接你的 ChatGPT 账号，可以关闭此页面并返回 Salt Player。")
                        )
                        return CallbackPayload(code = code, clientId = issuedClientId)
                    }
                }
            }
        }
    }

    private fun writeHttpResponse(socket: Socket, statusCode: Int, statusText: String, htmlBody: String) {
        val bodyBytes = htmlBody.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
            if (bodyBytes.isNotEmpty()) {
                append("Content-Type: text/html; charset=UTF-8\r\n")
            }
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(StandardCharsets.US_ASCII))
        if (bodyBytes.isNotEmpty()) {
            out.write(bodyBytes)
        }
        out.flush()
    }

    private fun openSystemBrowser(url: String): Boolean {
        val desktopOk = runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(url))
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (desktopOk) return true

        // Windows 兜底：使用 rundll32 打开默认浏览器（避免 cmd 对 & 字符转义问题）
        return runCatching {
            ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start()
            true
        }.getOrDefault(false)
    }

    /**
     * 获取有效的 Bearer Access Token；若临近过期或 forceRefresh=true，则自动通过轮换 Refresh Token 刷新。
     */
    @Synchronized
    fun getValidAccessToken(forceRefresh: Boolean = false): String {
        val state = loadState()
        if (!state.isSignedIn()) {
            throw IllegalStateException("尚未登录 ChatGPT 订阅账号，请在「模型与预设管理」中点击「使用 ChatGPT 登录」。")
        }

        val nowSec = System.currentTimeMillis() / 1000L
        if (!forceRefresh && state.accessToken.isNotBlank() && state.expiresAtEpochSec > nowSec + 90L) {
            return state.accessToken
        }

        if (state.refreshToken.isBlank()) {
            if (!forceRefresh && state.accessToken.isNotBlank()) {
                return state.accessToken
            }
            throw IllegalStateException("ChatGPT 登录令牌已过期且无法自动刷新，请重新点击「使用 ChatGPT 登录」。")
        }

        val clientId = state.clientId.ifBlank {
            throw IllegalStateException("缺少已签发的 ChatGPT Client ID，请重新点击「使用 ChatGPT 登录」。")
        }

        val refreshedJson = try {
            refreshAccessToken(clientId = clientId, refreshToken = state.refreshToken)
        } catch (e: Exception) {
            val msg = e.message.orEmpty()
            if (msg.contains("invalid_grant", ignoreCase = true) || msg.contains("HTTP 400") || msg.contains("HTTP 401")) {
                signOut(resetClientRegistration = false)
                throw IllegalStateException("ChatGPT 登录已过期或被撤销，请在「模型与预设管理」中重新点击「使用 ChatGPT 登录」。", e)
            }
            throw e
        }

        val updated = mergeTokenResponse(
            base = state,
            fallbackClientId = clientId,
            tokenJson = refreshedJson
        )
        saveState(updated)
        return updated.accessToken
    }

    private fun exchangeAuthorizationCode(
        clientId: String,
        code: String,
        redirectUri: String,
        codeVerifier: String
    ): JSONObject {
        val form = linkedMapOf(
            "grant_type" to "authorization_code",
            "client_id" to clientId,
            "code" to code,
            "redirect_uri" to redirectUri,
            "code_verifier" to codeVerifier,
            "resource" to API_RESOURCE
        )
        return postForm(TOKEN_ENDPOINT, form)
    }

    private fun refreshAccessToken(
        clientId: String,
        refreshToken: String
    ): JSONObject {
        val form = linkedMapOf(
            "grant_type" to "refresh_token",
            "client_id" to clientId,
            "refresh_token" to refreshToken,
            "resource" to API_RESOURCE
        )
        return postForm(TOKEN_ENDPOINT, form)
    }

    private fun postForm(url: String, params: Map<String, String>): JSONObject {
        val body = params.entries.joinToString("&") { (k, v) ->
            "${urlEncode(k)}=${urlEncode(v)}"
        }
        val conn = URI.create(url).toURL().openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("User-Agent", BuildInfo.USER_AGENT)
        try {
            conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val raw = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val errText = extractOAuthError(raw)
                throw IllegalStateException("ChatGPT OAuth 令牌请求失败（HTTP $code）：$errText")
            }
            return JSONObject(raw)
        } catch (e: IOException) {
            throw IllegalStateException("无法连接 OpenAI 认证服务器（auth.openai.com）：${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            conn.disconnect()
        }
    }

    internal fun mergeTokenResponse(
        base: ChatGptAuthState,
        fallbackClientId: String,
        tokenJson: JSONObject
    ): ChatGptAuthState {
        val accessToken = tokenJson.optString("access_token", "").trim()
        if (accessToken.isBlank()) {
            throw IllegalStateException("OpenAI 认证服务器未返回 access_token")
        }
        val returnedScope = tokenJson.optString("scope", "").trim()
        if (returnedScope.isNotBlank() && !hasDirectPlanUsageScope(returnedScope)) {
            throw IllegalStateException("当前 ChatGPT 账号未获得订阅额度权限（需要 ChatGPT Plus / Pro 订阅，或在授权页勾选允许使用订阅额度）。")
        }
        val refreshToken = tokenJson.optString("refresh_token", "").trim().ifBlank { base.refreshToken }
        val idToken = tokenJson.optString("id_token", "").trim().ifBlank { base.idToken }
        val expiresIn = tokenJson.optLong("expires_in", 3600L).coerceAtLeast(60L)
        val expiresAt = (System.currentTimeMillis() / 1000L) + expiresIn

        val claims = decodeJwtPayload(idToken)
        val audClientId = extractAudienceClientId(claims)
        val resolvedClientId = listOf(
            tokenJson.optString("client_id", "").trim(),
            fallbackClientId.takeUnless { it == DYNAMIC_CLIENT_ID }.orEmpty(),
            audClientId,
            base.clientId
        ).firstOrNull { it.isNotBlank() && it != DYNAMIC_CLIENT_ID }.orEmpty()

        val email = claims?.optString("email", "")?.trim().orEmpty().ifBlank { base.accountEmail }
        val name = claims?.optString("name", "")?.trim().orEmpty().ifBlank { base.accountName }

        return base.copy(
            clientId = resolvedClientId,
            accessToken = accessToken,
            refreshToken = refreshToken,
            idToken = idToken,
            expiresAtEpochSec = expiresAt,
            accountEmail = email,
            accountName = name
        )
    }

    internal fun buildAuthorizeUrl(
        existingClientId: String,
        extAgentHostId: String,
        redirectUri: String,
        state: String,
        nonce: String,
        codeChallenge: String
    ): String {
        val isFirstTimeRegistration = existingClientId.trim().isBlank() || existingClientId.trim() == DYNAMIC_CLIENT_ID
        val effectiveClientId = if (isFirstTimeRegistration) DYNAMIC_CLIENT_ID else existingClientId.trim()
        val params = linkedMapOf(
            "client_id" to effectiveClientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to REQUIRED_SCOPES,
            "resource" to API_RESOURCE,
            "state" to state,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "nonce" to nonce,
            "ext_agent_host_id" to extAgentHostId
        )
        // 按 OpenAI 官方 SIWC 文档：agent_name_hint 仅在首次动态注册时携带，重授权时省略
        if (isFirstTimeRegistration) {
            params["agent_name_hint"] = AGENT_NAME_HINT
        }
        val query = params.entries.joinToString("&") { (k, v) ->
            "${urlEncode(k)}=${urlEncode(v)}"
        }
        return "$AUTHORIZE_ENDPOINT?$query"
    }

    private fun readFromDisk(): ChatGptAuthState {
        val loaded = authDocument.load()
        val obj = (loaded as? JsonLoadResult.Loaded)?.value
        if (obj != null) {
            val hostId = obj.optString("extAgentHostId", "").trim()
                .ifBlank { generateHostId() }
            val state = ChatGptAuthState(
                extAgentHostId = hostId,
                clientId = obj.optString("clientId", "").trim(),
                accessToken = obj.optString("accessToken", "").trim(),
                refreshToken = obj.optString("refreshToken", "").trim(),
                idToken = obj.optString("idToken", "").trim(),
                expiresAtEpochSec = obj.optLong("expiresAtEpochSec", 0L),
                accountEmail = obj.optString("accountEmail", "").trim(),
                accountName = obj.optString("accountName", "").trim()
            )
            if (obj.optString("extAgentHostId", "").isBlank()) {
                writeToDisk(state)
            }
            return state
        }
        val fresh = ChatGptAuthState(extAgentHostId = generateHostId())
        if (loaded == JsonLoadResult.Missing) writeToDisk(fresh)
        return fresh
    }

    private fun writeToDisk(state: ChatGptAuthState) {
            val obj = JSONObject()
                .put("schemaVersion", SCHEMA_VERSION)
                .put("extAgentHostId", state.extAgentHostId)
                .put("clientId", state.clientId)
                .put("accessToken", state.accessToken)
                .put("refreshToken", state.refreshToken)
                .put("idToken", state.idToken)
                .put("expiresAtEpochSec", state.expiresAtEpochSec)
                .put("accountEmail", state.accountEmail)
                .put("accountName", state.accountName)
            authDocument.write(obj)
    }

    private fun generateRandomBase64Url(numBytes: Int): String {
        val bytes = ByteArray(numBytes)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    internal fun buildBrowserHtml(success: Boolean, title: String, detail: String): String {
        fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
        val safeTitle = escape(title)
        val safeDetail = escape(detail)
        val accent = if (success) "#16A34A" else "#DC2626"
        val badge = if (success) "✓" else "!"
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8" />
              <title>$safeTitle - Aura</title>
              <style>
                body { font-family: "Microsoft YaHei UI", system-ui, sans-serif; background: #f6f7f9; color: #18181b; display: flex; align-items: center; justify-content: center; height: 100vh; margin: 0; }
                .card { background: #fff; border: 1px solid #e4e7ec; border-radius: 16px; padding: 32px 36px; max-width: 420px; text-align: center; box-shadow: 0 8px 28px rgba(0,0,0,0.06); }
                .badge { width: 48px; height: 48px; border-radius: 50%; background: ${accent}18; color: $accent; font-size: 24px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center; margin-bottom: 14px; }
                h2 { margin: 0 0 8px; font-size: 18px; }
                p { margin: 0; font-size: 13px; color: #667085; line-height: 1.6; }
              </style>
            </head>
            <body>
              <div class="card">
                <div class="badge">$badge</div>
                <h2>$safeTitle</h2>
                <p>$safeDetail</p>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    internal data class CallbackPayload(val code: String, val clientId: String)

    companion object {
        const val SCHEMA_VERSION = 1
        const val AUTHORIZE_ENDPOINT = "https://auth.openai.com/api/accounts/authorize"
        const val TOKEN_ENDPOINT = "https://auth.openai.com/api/accounts/oauth/token"
        const val API_RESOURCE = "https://api.openai.com/v1"
        const val DYNAMIC_CLIENT_ID = "dynamic_agent_client"
        const val AGENT_NAME_HINT = "Aura (Salt Player)"
        const val REQUIRED_SCOPES = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"

        private fun generateHostId(): String = "urn:uuid:${UUID.randomUUID()}"

        internal fun computeS256Challenge(verifier: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(verifier.toByteArray(StandardCharsets.US_ASCII))
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        internal fun parseQueryParams(rawQuery: String): Map<String, String> {
            if (rawQuery.isBlank()) return emptyMap()
            val map = LinkedHashMap<String, String>()
            rawQuery.split('&').forEach { pair ->
                if (pair.isBlank()) return@forEach
                val idx = pair.indexOf('=')
                if (idx >= 0) {
                    // 保留字面 '+'，避免 OAuth code / token 中的 '+' 被 URLDecoder 误转为空格导致 invalid_grant
                    val key = URLDecoder.decode(pair.substring(0, idx).replace("+", "%2B"), StandardCharsets.UTF_8)
                    val value = URLDecoder.decode(pair.substring(idx + 1).replace("+", "%2B"), StandardCharsets.UTF_8)
                    map[key] = value
                } else {
                    map[URLDecoder.decode(pair.replace("+", "%2B"), StandardCharsets.UTF_8)] = ""
                }
            }
            return map
        }

        internal fun decodeJwtPayload(jwt: String): JSONObject? {
            if (jwt.isBlank()) return null
            val parts = jwt.split('.')
            if (parts.size < 2) return null
            return runCatching {
                val decoded = Base64.getUrlDecoder().decode(parts[1])
                JSONObject(String(decoded, StandardCharsets.UTF_8))
            }.getOrNull()
        }

        private fun extractAudienceClientId(claims: JSONObject?): String {
            if (claims == null) return ""
            val aud = claims.opt("aud")
            return when (aud) {
                is String -> aud.trim()
                is org.json.JSONArray -> (0 until aud.length())
                    .mapNotNull { aud.optString(it, "").trim().takeIf { s -> s.isNotBlank() } }
                    .firstOrNull { it.startsWith("oaiapp_") }
                    .orEmpty()
                else -> ""
            }
        }

        internal fun extractIssuedClientId(query: Map<String, String>): String =
            query["issued_client_id"].orEmpty().trim()
                .ifBlank { query["client_id"].orEmpty().trim() }

        internal fun hasDirectPlanUsageScope(scope: String): Boolean =
            scope.split(Regex("\\s+")).any { it == "chatgpt.tokens.use.direct" }

        private fun extractOAuthError(raw: String): String {
            return runCatching {
                val obj = JSONObject(raw)
                val nestedErr = obj.optJSONObject("error")
                if (nestedErr != null) {
                    val code = nestedErr.optString("code", "").trim()
                    val msg = nestedErr.optString("message", "").trim()
                    return@runCatching when {
                        code.isNotBlank() && msg.isNotBlank() -> "$code ($msg)"
                        msg.isNotBlank() -> msg
                        code.isNotBlank() -> code
                        else -> raw.take(250)
                    }
                }
                val err = obj.optString("error", "").trim()
                val desc = obj.optString("error_description", "").trim()
                    .ifBlank { obj.optString("message", "").trim() }
                when {
                    err.isNotBlank() && desc.isNotBlank() -> "$err ($desc)"
                    desc.isNotBlank() -> desc
                    err.isNotBlank() -> "$err · ${raw.take(200)}"
                    else -> raw.take(250)
                }
            }.getOrDefault(raw.take(250))
        }

        private fun urlEncode(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
    }
}
