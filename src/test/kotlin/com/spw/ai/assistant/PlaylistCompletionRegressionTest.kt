package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.*

class PlaylistCompletionRegressionTest {
    private val providers = listOf(ApiProvider.CUSTOM, ApiProvider.ANTHROPIC, ApiProvider.CHATGPT_SUBSCRIPTION)

    private fun response(provider: ApiProvider, text: String = "", tool: String? = null, args: String = "{}", id: String = "call1"): String {
        val events = mutableListOf<JSONObject>()
        fun event(obj: JSONObject) { events.add(obj) }
        when (provider) {
            ApiProvider.ANTHROPIC -> {
                if (text.isNotEmpty()) event(JSONObject().put("type", "content_block_start").put("index", 0)
                    .put("content_block", JSONObject().put("type", "text").put("text", text)))
                if (tool != null) {
                    event(JSONObject().put("type", "content_block_start").put("index", 1)
                        .put("content_block", JSONObject().put("type", "tool_use").put("id", id).put("name", tool).put("input", JSONObject(args))))
                }
                event(JSONObject().put("type", "message_stop"))
            }
            ApiProvider.CHATGPT_SUBSCRIPTION -> {
                if (text.isNotEmpty()) event(JSONObject().put("type", "response.output_text.delta").put("delta", text))
                if (tool != null) event(JSONObject().put("type", "response.output_item.done")
                    .put("item", JSONObject().put("type", "function_call").put("call_id", id).put("name", tool).put("arguments", args)))
                event(JSONObject().put("type", "response.completed"))
            }
            else -> {
                val delta = JSONObject()
                if (text.isNotEmpty()) delta.put("content", text)
                if (tool != null) delta.put("tool_calls", JSONArray().put(JSONObject().put("index", 0).put("id", id).put("type", "function")
                    .put("function", JSONObject().put("name", tool).put("arguments", args))))
                event(JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", delta))))
            }
        }
        return events.joinToString("") { "data: $it\n\n" } + if (provider == ApiProvider.CUSTOM) "data: [DONE]\n\n" else ""
    }

    private fun serve(replies: List<String>, run: (Int) -> Unit): List<JSONObject> =
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val received = CompletableFuture.supplyAsync {
                replies.map { reply ->
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val input = socket.getInputStream()
                        val headers = ByteArrayOutputStream()
                        while (!headers.toString(Charsets.US_ASCII).endsWith("\r\n\r\n")) {
                            val byte = input.read()
                            check(byte >= 0)
                            headers.write(byte)
                        }
                        val length = Regex("(?i)Content-Length: (\\d+)").find(headers.toString(Charsets.US_ASCII))!!.groupValues[1].toInt()
                        val body = JSONObject(input.readNBytes(length).toString(Charsets.UTF_8))
                        val bytes = reply.toByteArray(Charsets.UTF_8)
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes)
                            flush()
                        }
                        body
                    }
                }.also { server.close() }
            }
            run(server.localPort)
            received.get(5, TimeUnit.SECONDS)
        }

    private fun complete(provider: ApiProvider, port: Int, prompt: String,
                         proposals: MutableList<PlaylistProposal>, played: MutableList<String>,
                         events: ConversationEvents = ConversationEvents(), cancellation: RequestCancellation = RequestCancellation()): String {
        val track = MediaItem("Song", "Artist", "Album", "Artist", "C:/Synthetic/track.flac", "track1", 2020, "Pop", 1, 1000L, false, true)
        val library = testLibrary({ true }, { listOf(track) }, currentMediaProvider = { null }, isPlayingProvider = { false })
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun controlPlayback(action: String, seekMs: Long?, volume: Float?, speed: Float?, mode: String?): Result<String> {
                played.add(action)
                return Result.success("changed")
            }
            override fun playTracks(tracks: List<SavedPlaylistTrack>, startIndex: Int, ensureListLoop: Boolean): Result<QueuePlayOutcome> {
                played.add("playTracks")
                return Result.success(QueuePlayOutcome(tracks.size))
            }
        }
        library.ensureLoaded()
        val registry = AuraToolRegistry(library, host)
        val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:$port/v1", "fixture", "fixture", "", 10)
        return try {
            when (provider) {
                ApiProvider.ANTHROPIC -> AnthropicRunner(LlmHttpTransport(), registry)
                    .runToolLoop("fixture", emptyList(), prompt, settings, events.onStatus, events.onDelta,
                        events.onReasoningDelta, isCancelled = { cancellation.isCancelled }, onProposal = proposals::add,
                        onActivity = events.onActivity, onDraft = events.onDraft).text
                ApiProvider.CHATGPT_SUBSCRIPTION -> OpenAiResponsesRunner(LlmHttpTransport(), registry) { "fixture" }
                    .runToolLoop("fixture", mutableListOf(JSONObject().put("role", "user").put("content", prompt)), settings,
                        events.onStatus, events.onDelta, events.onReasoningDelta, isCancelled = { cancellation.isCancelled }, onProposal = proposals::add,
                        onActivity = events.onActivity, onDraft = events.onDraft).text
                else -> OpenAiClient(library, registry) { "fixture" }
                    .complete(ConversationRequest(1, "fixture", prompt, settings, emptyList(), cancellation), events).let {
                        assertEquals(listOf(prompt, it.reply.text), it.history.map { message -> message.getString("content") },
                            "阶段核对指令和候选草稿不能进入持久化对话历史")
                        it.reply.proposal?.let(proposals::add)
                        it.reply.text
                    }
            }
        } finally { registry.close() }
    }

    private fun names(provider: ApiProvider, body: JSONObject): List<String> {
        val tools = body.optJSONArray("tools") ?: return emptyList()
        return (0 until tools.length()).mapNotNull { index ->
            val tool = tools.getJSONObject(index)
            if (ProviderWebSearch.isBuiltInWebSearchTool(tool)) return@mapNotNull null
            if (provider == ApiProvider.CUSTOM) tool.getJSONObject("function").getString("name") else tool.getString("name")
        }
    }

    @Test
    fun `normal playlist generation uses only search proposal and real answer rounds`() {
        for (provider in providers) for (searches in listOf(1, 6, 16)) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            val replies = List(searches) { response(provider, tool = "search_tracks") } + listOf(
                response(provider, tool = "propose_playlist", args = """{"title":"推荐","track_indices":[1]}""", id = "card1"),
                response(provider, "请点击卡片播放。"))
            val requests = serve(replies) { port ->
                assertEquals("请点击卡片播放。", complete(provider, port, "生成推荐歌单", proposals, played))
                assertEquals(listOf("Song"), proposals.single().tracks.map { it.item.title })
                assertTrue(played.isEmpty())
            }
            assertEquals(searches + 2, requests.size)
            assertTrue(requests.all { names(provider, it).size == AuraToolSchemas.toolNames().size })
            assertTrue(requests.last().toString().contains("card1"))
        }
    }

    @Test
    fun `round eighteen executes returned tools and delivers local status without a nineteenth request`() {
        for (provider in providers) for (lastTool in listOf("search_tracks", "propose_playlist", "personal_preferences")) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            val args = when (lastTool) {
                "propose_playlist" -> """{"title":"推荐","track_indices":[1]}"""
                "personal_preferences" -> """{"action":"remember","rule":"测试规则"}"""
                else -> "{}"
            }
            val replies = List(17) { response(provider, tool = "search_tracks") } + response(provider, tool = lastTool, args = args)
            val requests = serve(replies) { port ->
                val text = complete(provider, port, "生成歌单", proposals, played)
                assertTrue(text.contains("18 轮"))
                assertTrue(text.contains("不是服务商账号额度耗尽"))
                assertEquals(if (lastTool == "propose_playlist") 1 else 0, proposals.size)
                if (lastTool == "personal_preferences") assertTrue(text.contains("待确认 1 项"))
                assertTrue(played.isEmpty())
            }
            assertEquals(18, requests.size)
        }
    }

    @Test
    fun `queries and undelivered playlist requests finish without automatic verification`() {
        for (provider in providers) for (prompt in listOf("曲库里有没有 Song？", "生成推荐歌单")) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            val requests = serve(listOf(response(provider, tool = "search_tracks"), response(provider, "找到一首歌，尚未生成卡片。"))) { port ->
                assertEquals("找到一首歌，尚未生成卡片。", complete(provider, port, prompt, proposals, played))
                assertTrue(proposals.isEmpty())
                assertTrue(played.isEmpty())
            }
            assertEquals(2, requests.size)
        }
    }

    @Test
    fun `invalid playlist indices are returned to the model with no fabricated card or extra rewrite`() {
        for (provider in providers) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            val requests = serve(listOf(response(provider, tool = "propose_playlist", args = """{"title":"错误编号","track_indices":[999]}""", id = "bad1"),
                response(provider, "无法生成：编号无效。"))) { port ->
                assertEquals("无法生成：编号无效。", complete(provider, port, "生成歌单", proposals, played))
                assertTrue(proposals.isEmpty())
                assertTrue(played.isEmpty())
            }
            assertTrue(requests.last().toString().contains("bad1"))
        }
    }

    @Test
    fun `explicit playback remains available and executes once before answering`() {
        for (provider in providers) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            serve(listOf(response(provider, tool = "control_playback", args = """{"action":"pause"}"""), response(provider, "已暂停。"))) { port ->
                assertEquals("已暂停。", complete(provider, port, "暂停播放", proposals, played))
                assertEquals(listOf("pause"), played)
            }
        }
    }

    @Test
    fun `cancelling a buffered final round prevents commit and additional requests`() {
        for (provider in providers) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            val cancellation = RequestCancellation()
            val body = StringBuilder()
            serve(listOf(response(provider, tool = "search_tracks"), response(provider, "就绪。"))) { port ->
                assertFailsWith<InterruptedException> {
                    complete(provider, port, "生成歌单", proposals, played, ConversationEvents(
                        onDraft = { cancellation.signal().forEach { cancel -> cancel() } }, onDelta = { body.append(it) }), cancellation)
                }
                assertEquals("", body.toString())
                assertTrue(proposals.isEmpty())
                assertTrue(played.isEmpty())
            }
        }
    }
}
