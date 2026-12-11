package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalBridgeServerTest {
    @Test
    fun `chat bridge resolves historical preview references only when returning the image`() {
        val directory = TestWorkspace.directory("bridge-preview-reference-")
        val preview = java.util.Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3))
        val reference = CoverPreviewStore(directory.resolve("cover-previews")).save(preview)
        val action = PendingHostAction(id = "review", toolName = "track_cover", title = "封面",
            summary = "合成审阅", argsJson = "", coverPreviewReference = reference)
        val library = testLibrary()
        val registry = AuraToolRegistry(library)
        val server = LocalBridgeServer({ registry }, library, { JSONObject() },
            { Result.success(ChatReply("审阅", null, pendingActions = listOf(action))) }, directory, 0)
        try {
            val port = server.start().getOrThrow()
            val (status, body) = rawHttp(port, "POST", "/v1/chat", auth = "Bearer ${server.activeToken}",
                body = JSONObject().put("prompt", "合成任务").toString())
            assertEquals(200, status)
            assertEquals(preview, body.getJSONArray("pending_actions").getJSONObject(0).getString("cover_preview_base64"))
            assertEquals("", action.coverPreview, "外部请求不能把图片写回常驻历史")
        } finally { server.stop(); registry.close() }
    }

    @Test
    fun `connection quota returns busy then recovers after active request completes`() {
        val library = testLibrary()
        val registry = AuraToolRegistry(library)
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val server = LocalBridgeServer({ registry }, library, {
            entered.countDown()
            check(release.await(3, java.util.concurrent.TimeUnit.SECONDS))
            JSONObject().put("fixture", true)
        }, { error("unused") }, TestWorkspace.directory("bridge-quota-"), 0, maxConnections = 1)
        try {
            val port = server.start().getOrThrow()
            val auth = "Bearer ${server.activeToken}"
            val active = java.util.concurrent.CompletableFuture.supplyAsync { rawHttp(port, "GET", "/v1/state", auth = auth) }
            assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(503, rawHttp(port, "GET", "/v1/state", auth = auth).first)
            release.countDown()
            assertEquals(200, active.get(3, java.util.concurrent.TimeUnit.SECONDS).first)
            // 单个 worker 返回响应到退出 finally 之间有短暂交接窗口。
            var status = 503
            repeat(50) {
                if (status == 503) {
                    Thread.sleep(10)
                    status = rawHttp(port, "GET", "/v1/state", auth = auth).first
                }
            }
            assertEquals(200, status)
        } finally { release.countDown(); server.stop(); registry.close() }
    }

    @Test
    fun `stop closes incomplete client reads and restart rotates authentication`() {
        val library = testLibrary()
        val registry = AuraToolRegistry(library)
        val server = LocalBridgeServer({ registry }, library, { JSONObject() }, { error("unused") },
            TestWorkspace.directory("bridge-restart-"), 0)
        try {
            val port = server.start().getOrThrow()
            val oldToken = server.activeToken
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 3000
                socket.getOutputStream().write("POST /v1/tools/call HTTP/1.1\r\n".toByteArray())
                assertEquals(200, rawHttp(port, "GET", "/v1/state", auth = "Bearer $oldToken").first)
                server.stop()
                val closed = try { socket.getInputStream().read() == -1 } catch (_: java.net.SocketException) { true }
                assertTrue(closed, "停用应关闭未完成请求，不能只中断工作线程")
            }
            val newPort = server.start().getOrThrow()
            assertFalse(oldToken == server.activeToken)
            assertEquals(401, rawHttp(newPort, "GET", "/v1/state", auth = "Bearer $oldToken").first)
            assertEquals(200, rawHttp(newPort, "GET", "/v1/state", auth = "Bearer ${server.activeToken}").first)
        } finally { server.stop(); registry.close() }
    }

    @Test
    fun `ambiguous or truncated HTTP framing never reaches application handlers`() {
        val library = testLibrary()
        val registry = AuraToolRegistry(library)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val server = LocalBridgeServer({ registry }, library, { calls.incrementAndGet(); JSONObject() },
            { calls.incrementAndGet(); Result.success(ChatReply("unexpected", null)) }, TestWorkspace.directory("bridge-framing-"), 0)
        try {
            val port = server.start().getOrThrow()
            for (extraHeaders in listOf("Content-Length: -1\r\n", "Content-Length: nope\r\n",
                    "Content-Length: 300000\r\n", "Content-Length: 1\r\nContent-Length: 1\r\n",
                    "Transfer-Encoding: chunked\r\n", "Content-Length: 99\r\n")) {
                Socket("127.0.0.1", port).use { socket ->
                    socket.soTimeout = 3000
                    val request = "POST /v1/chat HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nAuthorization: Bearer ${server.activeToken}\r\n$extraHeaders\r\n{}"
                    socket.getOutputStream().write(request.toByteArray(StandardCharsets.UTF_8))
                    socket.shutdownOutput()
                    val response = socket.getInputStream().bufferedReader().readText()
                    assertTrue(response.startsWith("HTTP/1.1 400"), response)
                }
            }
            assertEquals(0, calls.get())
        } finally { server.stop(); registry.close() }
    }

    @Test
    fun `unexpected application failures return generic errors without exposing exception content`() {
        val library = testLibrary()
        val registry = AuraToolRegistry(library)
        val server = LocalBridgeServer({ registry }, library, { throw java.io.IOException("secret fixture credential") },
            { error("unused") }, TestWorkspace.directory("bridge-error-"), 0)
        try {
            val port = server.start().getOrThrow()
            val (status, body) = rawHttp(port, "GET", "/v1/state", auth = "Bearer ${server.activeToken}")
            assertEquals(500, status)
            assertTrue(body.getString("error").contains("结果需核实"))
            assertFalse(body.toString().contains("secret fixture"))
        } finally { server.stop(); registry.close() }
    }

    @Test
    fun `external metadata calls expose nested schema and require confirmation of the exact preview ID`() {
        val library = testLibrary().apply { ensureLoaded() }
        var writes = 0
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun readTrackMetadata(track: SavedPlaylistTrack) = Result.success(
                HostTrackMetadata(track, mapOf(MetadataField.ALBUM to listOf("Original album")), 10, "0", "file"))
            override fun writeTrackMetadata(expected: HostTrackMetadata, patch: Map<MetadataField, String>): Result<HostMetadataWriteOutcome> {
                writes++
                assertEquals(mapOf(MetadataField.ALBUM to "New album"), patch)
                return Result.success(HostMetadataWriteOutcome(true, "已写入并核实"))
            }
            override fun scanSpecificPaths(rawPaths: List<String>, rereadExisting: Boolean) = Result.success(ScanPathsOutcome(1, 1, 1, true))
        }
        val registry = AuraToolRegistry(library, host)
        val server = LocalBridgeServer(toolRegistryProvider = { registry }, libraryService = library,
            stateProvider = { JSONObject() }, chatHandler = { error("Direct metadata calls must not invoke a model") },
            dataDir = TestWorkspace.directory("metadata-bridge-"), bindPort = 0)
        try {
            val port = server.start().getOrThrow()
            val auth = "Bearer ${server.activeToken}"
            val (_, tools) = rawHttp(port, "GET", "/v1/tools", auth = auth)
            assertTrue(tools.toString().contains("edit_track_metadata"))
            assertTrue(tools.toString().contains("album_artist"))
            val body = JSONObject().put("name", "edit_track_metadata").put("confirm", true).put("arguments",
                JSONObject("""{"edits":[{"track_index":1,"fields":{"album":"New album"}}]}"""))
            val (_, preview) = rawHttp(port, "POST", "/v1/tools/call", auth = auth, body = body.toString())
            assertTrue(preview.getBoolean("requires_confirmation"))
            assertEquals(0, writes)
            val pending = preview.getJSONObject("pending_action")
            assertTrue(pending.getString("summary").contains("Original album"))
            assertTrue(pending.getString("summary").contains("New album"))
            val confirm = JSONObject().put("action_id", pending.getString("id")).toString()
            val (_, result) = rawHttp(port, "POST", "/v1/actions/confirm", auth = auth, body = confirm)
            assertTrue(result.getBoolean("ok"))
            val completed = result.getJSONObject("pending_action")
            assertEquals(pending.getJSONArray("metadata_preview").toString(), completed.getJSONArray("metadata_preview").toString())
            val trackResult = completed.getJSONObject("metadata_result").getJSONArray("tracks").getJSONObject(0)
            assertEquals(1, trackResult.getInt("index"))
            assertEquals("VERIFIED", trackResult.getString("status"))
            assertEquals("已写入并核实", trackResult.getString("message"))
            val (_, duplicate) = rawHttp(port, "POST", "/v1/actions/confirm", auth = auth, body = confirm)
            assertEquals(completed.getJSONObject("metadata_result").toString(),
                duplicate.getJSONObject("pending_action").getJSONObject("metadata_result").toString())
            assertEquals(1, writes)
            val (_, filePreview) = rawHttp(port, "POST", "/v1/tools/call", auth = auth,
                body = """{"name":"remove_library_tracks","arguments":{"track_indices":[1]}}""")
            assertTrue(filePreview.getBoolean("requires_confirmation"))
            val reviewed = filePreview.getJSONObject("pending_action")
            assertTrue(reviewed.getString("review_details").contains("qingtian.flac"))
            assertEquals("pending", reviewed.getString("status"))
            assertEquals("", reviewed.getString("cover_preview_base64"))
            assertEquals(1, writes)
        } finally { server.stop(); registry.close() }
    }

    private fun testLibrary(): LibraryService {
        val tracks = listOf(
            MediaItem(
                title = "晴天",
                artist = "周杰伦",
                album = "叶惠美",
                albumArtist = "周杰伦",
                path = "D:/Music/qingtian.flac",
                id = "1",
                year = 2003,
                genre = "Pop",
                number = 1,
                duration = 269_000L,
                isFavorite = true,
                readable = true
            )
        )
        return testLibrary(
            permissionChecker = { true },
            tracksLoader = { tracks },
            currentMediaProvider = { tracks.first() },
            isPlayingProvider = { true }
        )
    }

    private fun rawHttpText(
        port: Int,
        method: String,
        path: String,
        host: String = "127.0.0.1:$port",
        auth: String? = null,
        origin: String? = null,
        body: String? = null
    ): Pair<Int, String> {
        Socket("127.0.0.1", port).use { sock ->
            sock.soTimeout = 5000
            val bodyBytes = body?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
            val req = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: $host\r\n")
                if (auth != null) append("Authorization: $auth\r\n")
                if (origin != null) append("Origin: $origin\r\n")
                if (body != null) {
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ${bodyBytes.size}\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            val out = sock.getOutputStream()
            out.write(req.toByteArray(StandardCharsets.UTF_8))
            if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
            out.flush()

            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
            val statusLine = reader.readLine() ?: error("empty response")
            val status = statusLine.split(' ')[1].toInt()
            var line: String?
            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                // skip headers
            }
            return status to reader.readText()
        }
    }

    private fun rawHttp(
        port: Int,
        method: String,
        path: String,
        host: String = "127.0.0.1:$port",
        auth: String? = null,
        origin: String? = null,
        body: String? = null
    ): Pair<Int, JSONObject> {
        val (status, respBody) = rawHttpText(port, method, path, host, auth, origin, body)
        return status to JSONObject(respBody)
    }

    @Test
    fun `LocalBridgeServer enforces auth, origin, host security and serves tools and chat`() {
        val tempDir = TestWorkspace.directory("aura-bridge-test-")
        val lib = testLibrary().apply { ensureLoaded() }
        var clearCalls = 0
        val fakeHost = object : AuraHostActions {
        override fun readTrackCover(track: SavedPlaylistTrack): Result<HostTrackCover> = Result.failure(UnsupportedOperationException())
        override fun writeTrackCover(expected: HostTrackCover, asset: CoverAsset): Result<HostMetadataWriteOutcome> = Result.failure(UnsupportedOperationException())
        override fun removeLibraryTracks(tracks: List<SavedPlaylistTrack>): Result<Int> = Result.failure(UnsupportedOperationException())
        override fun relocateLibraryTrack(track: SavedPlaylistTrack, destination: String): Result<Unit> = Result.failure(UnsupportedOperationException())
            override fun readMetadataGenres() = Result.success(listOf(HostMetadataGenre("Pop", listOf("Pop"))))
            override fun readTrackMetadata(track: SavedPlaylistTrack): Result<HostTrackMetadata> = error("unused")
            override fun writeTrackMetadata(expected: HostTrackMetadata, patch: Map<MetadataField, String>): Result<HostMetadataWriteOutcome> = error("unused")
            override fun readOutputDevices() = Result.success(HostOutputDevices("system", emptyList()))
            override fun selectOutputDevice(deviceId: String) = Result.success("已切换")
            override fun readPlaybackDiagnostics() = Result.success(HostPlaybackDiagnostics(null, null, null, null, null, null, null, null, null))
            override fun sortNativePlaylist(playlistId: String, sortBy: String, descending: Boolean) = Result.success("已排序")
            override fun controlPlayback(action: String, seekMs: Long?, volume: Float?, speed: Float?, mode: String?) =
                Result.success("已执行:$action")
            override fun readPlaybackStatus() = HostPlaybackStatus("Playing", 1.0f, "Circle", "列表循环", 0, 1)
            override fun readCurrentQueue() = HostQueueSnapshot("Circle", "列表循环", 0, emptyList())
            override fun playTracks(tracks: List<SavedPlaylistTrack>, startIndex: Int, ensureListLoop: Boolean) =
                Result.success(QueuePlayOutcome(tracks.size))
            override fun appendTracksToQueue(tracks: List<SavedPlaylistTrack>) = Result.success(tracks.size)
            override fun playTrackNext(track: SavedPlaylistTrack) = Result.success(Unit)
            override fun removeTracksFromQueue(tracks: List<SavedPlaylistTrack>) = Result.success(tracks.size)
            override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Result.success(Unit)
            override fun playQueueIndex(index: Int) = Result.success(Unit)
            override fun clearPlaybackQueue(): Result<Unit> {
                clearCalls++
                return Result.success(Unit)
            }
            override fun listNativePlaylists() = Result.success(emptyList<HostPlaylistSummary>())
            override fun getNativePlaylistTracks(playlistId: String) = Result.success(emptyList<SavedPlaylistTrack>())
            override fun createNativePlaylist(title: String, description: String, tracks: List<SavedPlaylistTrack>) =
                Result.success(NativePlaylistSaveOutcome(title, tracks.size, 0))
            override fun addTracksToNativePlaylist(playlistId: String, tracks: List<SavedPlaylistTrack>) =
                Result.success(NativePlaylistEditOutcome(playlistId, "t", tracks.size))
            override fun removeTracksFromNativePlaylist(playlistId: String, tracks: List<SavedPlaylistTrack>) =
                Result.success(NativePlaylistEditOutcome(playlistId, "t", tracks.size))
            override fun updateNativePlaylist(playlistId: String, newTitle: String?, newDescription: String?) =
                Result.success(HostPlaylistSummary(playlistId, newTitle ?: "t", "", 0L, 0))
            override fun deleteNativePlaylist(playlistId: String) = Result.success("t")
            override fun setTracksFavorite(tracks: List<SavedPlaylistTrack>, favorite: Boolean) = Result.success(tracks.size)
            override fun listHostFolders() = Result.success(emptyList<HostLibraryFolder>())
            override fun addLibraryFolder(folderPath: String, customName: String, scanImmediately: Boolean) =
                Result.success(HostLibraryFolder("file:///$folderPath", folderPath, 0L, true, customName))
            override fun removeLibraryFolder(folderPathOrVri: String, removeTracksFromLibrary: Boolean) =
                Result.success(folderPathOrVri)
            override fun triggerLibraryScan(rebuild: Boolean) = Result.success("ok")
            override fun scanSpecificPaths(rawPaths: List<String>, rereadExisting: Boolean) =
                Result.success(ScanPathsOutcome(rawPaths.size, rawPaths.size, rawPaths.size, rereadExisting))
        }
        val registry = AuraToolRegistry(lib, fakeHost)
        val server = LocalBridgeServer(
            toolRegistryProvider = { registry },
            libraryService = lib,
            stateProvider = { JSONObject().put("trackCount", 1).put("isBusy", false) },
            chatHandler = { prompt -> Result.success(ChatReply("收到：$prompt", null)) },
            dataDir = tempDir,
            bindPort = 0
        )

        try {
            // Default bridge setting is OFF and persists cleanly to bridge_settings.json
            assertFalse(LocalBridgeServer.loadBridgeEnabled(tempDir))
            LocalBridgeServer.saveBridgeEnabled(true, tempDir)
            assertTrue(LocalBridgeServer.loadBridgeEnabled(tempDir))
            LocalBridgeServer.saveBridgeEnabled(false, tempDir)
            assertFalse(LocalBridgeServer.loadBridgeEnabled(tempDir))

            val port = server.start().getOrThrow()
            assertTrue(port > 0)
            assertTrue(Files.exists(server.discoveryFile))
            val token = server.activeToken
            assertTrue(token.length >= 32)

            // 0. Bootstrap /api/agent-guide & /api/skill/SKILL.md & bundled CLI work without token and NEVER leak token
            val (sGuide, guideText) = rawHttpText(port, "GET", "/api/agent-guide")
            assertEquals(200, sGuide)
            assertTrue(guideText.contains("install-skill"))
            assertTrue(guideText.contains("/api/cli/aura.exe"))
            assertFalse(guideText.contains("command = \"python\""))
            assertFalse(guideText.contains(token))

            val (sSkill, skillText) = rawHttpText(port, "GET", "/api/skill/SKILL.md")
            assertEquals(200, sSkill)
            assertTrue(skillText.contains("name: aura-spw"))
            assertFalse(skillText.contains(token))

            val (sCliPy, cliPyText) = rawHttpText(port, "GET", "/api/cli/aura.py")
            assertEquals(200, sCliPy)
            assertTrue(cliPyText.contains("install-skill"))

            val bundledCli = javaClass.getResourceAsStream("/cli/aura.exe")?.use { it.readBytes() }
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5000
                socket.getOutputStream().write("GET /api/cli/aura.exe HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n".toByteArray())
                socket.getOutputStream().flush()
                val bytes = socket.getInputStream().readBytes()
                val split = (0..bytes.size - 4).first { i -> bytes.sliceArray(i until i + 4).contentEquals(byteArrayOf(13, 10, 13, 10)) }
                val headers = String(bytes, 0, split, StandardCharsets.US_ASCII)
                assertTrue(headers.startsWith(if (bundledCli == null) "HTTP/1.1 404" else "HTTP/1.1 200"))
                if (bundledCli != null) {
                    assertTrue(bundledCli.copyOfRange(0, 2).contentEquals(byteArrayOf(77, 90)))
                    assertTrue(bytes.copyOfRange(split + 4, bytes.size).contentEquals(bundledCli))
                }
            }
            if (bundledCli != null && System.getProperty("os.name").startsWith("Windows")) {
                val executable = tempDir.resolve("aura.exe")
                Files.write(executable, bundledCli)
                val process = ProcessBuilder(executable.toString(), "--json", "status").apply {
                    environment()["AURA_BRIDGE_FILE"] = server.discoveryFile.toString()
                    environment()["HTTP_PROXY"] = "http://127.0.0.1:1"
                }.start()
                if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    error("原生 CLI 未能从真实离线 LocalBridgeServer 取得状态。")
                }
                val payload = JSONObject(process.inputStream.bufferedReader(StandardCharsets.UTF_8).readText())
                assertEquals(0, process.exitValue())
                assertTrue(payload.getBoolean("ok"))
                assertEquals(1, payload.getInt("trackCount"))
            }

            // Browser Origin still blocked even on /api/agent-guide
            val (sGuideOrigin, _) = rawHttp(port, "GET", "/api/agent-guide", origin = "https://evil.example")
            assertEquals(403, sGuideOrigin)

            // 1. Missing token -> 401
            val (s401, _) = rawHttp(port, "GET", "/v1/health")
            assertEquals(401, s401)

            // 2. Browser Origin header -> 403
            val (sOrigin, _) = rawHttp(port, "GET", "/v1/health", auth = "Bearer $token", origin = "https://evil.example")
            assertEquals(403, sOrigin)

            // 3. Rebinding Host header -> 403
            val (sHost, _) = rawHttp(port, "GET", "/v1/health", host = "evil.example:$port", auth = "Bearer $token")
            assertEquals(403, sHost)

            // 4. Valid health & tools list
            val (sHealth, healthJson) = rawHttp(port, "GET", "/v1/health", auth = "Bearer $token")
            assertEquals(200, sHealth)
            assertTrue(healthJson.getBoolean("ok"))

            val (sTools, toolsJson) = rawHttp(port, "GET", "/v1/tools", auth = "Bearer $token")
            assertEquals(200, sTools)
            assertEquals(AuraToolSchemas.toolNames().size, toolsJson.getInt("count"))

            // 5. Normal tool call
            val (sCall, callJson) = rawHttp(
                port,
                "POST",
                "/v1/tools/call",
                auth = "Bearer $token",
                body = JSONObject()
                    .put("name", "control_playback")
                    .put("arguments", JSONObject().put("action", "pause"))
                    .toString()
            )
            assertEquals(200, sCall)
            assertTrue(callJson.getBoolean("ok"))
            assertTrue(callJson.getString("message").contains("pause"))

            val (_, scheduled) = rawHttp(port, "POST", "/v1/tools/call", auth = "Bearer $token",
                body = JSONObject().put("name", "timer").put("arguments", JSONObject().put("action", "start").put("seconds", 60)
                    .put("tool_name", "control_playback").put("arguments", JSONObject().put("action", "next"))).toString())
            val taskId = scheduled.getJSONArray("tasks").getJSONObject(0).getString("id")
            assertEquals("scheduled", scheduled.getJSONArray("tasks").getJSONObject(0).getString("status"))
            val (_, cancelled) = rawHttp(port, "POST", "/v1/tools/call", auth = "Bearer $token",
                body = JSONObject().put("name", "timer").put("arguments", JSONObject().put("action", "cancel").put("task_id", taskId)).toString())
            assertEquals("cancelled", cancelled.getJSONArray("tasks").getJSONObject(0).getString("status"))

            // 确认必须引用服务登记的提案，同一 ID 重复提交只返回原结果。
            val (sGate, gateJson) = rawHttp(
                port,
                "POST",
                "/v1/tools/call",
                auth = "Bearer $token",
                body = JSONObject()
                    .put("name", "edit_playback_queue")
                    .put("arguments", JSONObject().put("action", "clear"))
                    .put("confirm", true)
                    .toString()
            )
            assertEquals(200, sGate)
            assertFalse(gateJson.getBoolean("ok"))
            assertTrue(gateJson.getBoolean("requires_confirmation"))
            assertEquals(0, clearCalls)

            for (invalid in listOf<Any>(org.json.JSONArray(), "{}", JSONObject.NULL, 123)) {
                val (status, result) = rawHttp(port, "POST", "/v1/tools/call", auth = "Bearer $token",
                    body = JSONObject().put("name", "scan_library").put("arguments", invalid).toString())
                assertEquals(400, status)
                assertFalse(result.getBoolean("ok"))
            }

            val (sConfirm, confirmJson) = rawHttp(
                port,
                "POST",
                "/v1/actions/confirm",
                auth = "Bearer $token",
                body = JSONObject()
                    .put("action_id", gateJson.getJSONObject("pending_action").getString("id"))
                    .toString()
            )
            assertEquals(200, sConfirm)
            assertTrue(confirmJson.getBoolean("ok"))
            assertEquals(1, clearCalls)
            val (_, repeated) = rawHttp(port, "POST", "/v1/actions/confirm", auth = "Bearer $token",
                body = JSONObject().put("action_id", gateJson.getJSONObject("pending_action").getString("id")).toString())
            assertTrue(repeated.getBoolean("ok"))
            assertEquals(1, clearCalls)

            // 7. Chat endpoint
            val (sChat, chatJson) = rawHttp(
                port,
                "POST",
                "/v1/chat",
                auth = "Bearer $token",
                body = JSONObject().put("prompt", "推荐两首歌").toString()
            )
            assertEquals(200, sChat)
            assertEquals("收到：推荐两首歌", chatJson.getString("text"))
        } finally {
            server.stop()
            val stopped = JSONObject(Files.readString(server.discoveryFile))
            assertFalse(stopped.getBoolean("running"))
            assertEquals("", stopped.getString("token"))
            assertEquals(0, stopped.getInt("port"))
            TestWorkspace.retain(tempDir)
        }
    }

    @Test
    fun `bridge exposes library initialization failures before invoking tools and loads an empty library once`() {
        val dir = TestWorkspace.directory("bridge-load-failure-")
        var fails = true
        var loads = 0
        var calls = 0
        val library = testLibrary({ true }, { loads++; if (fails) error("fixture") else emptyList() })
        val registry = AuraToolRegistry(library, object : AuraHostActions by SpwAuraHostActions {
            override fun triggerLibraryScan(rebuild: Boolean): Result<String> { calls++; return Result.success("done") }
        })
        val server = LocalBridgeServer({ registry }, library, { JSONObject() }, { Result.success(ChatReply("", null)) }, dir, 0)
        try {
            val port = server.start().getOrThrow()
            fun call(name: String) = rawHttp(port, "POST", "/v1/tools/call", auth = "Bearer ${server.activeToken}",
                body = JSONObject().put("name", name).toString())
            assertEquals(503, call("scan_library").first)
            assertEquals(0, calls)
            val timer = rawHttp(port, "POST", "/v1/tools/call", auth = "Bearer ${server.activeToken}",
                body = JSONObject().put("name", "timer").put("arguments", JSONObject().put("action", "status")).toString())
            assertEquals(200, timer.first)
            assertEquals(1, loads, "Timer queries must not require a working library")
            fails = false
            repeat(2) { assertEquals(200, call("get_library_summary").first) }
            assertEquals(2, loads)
        } finally { server.stop() }
    }
}
