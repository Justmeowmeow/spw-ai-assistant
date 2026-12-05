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
        return (0 until tools.length()).map { index ->
            val tool = tools.getJSONObject(index)
            if (provider == ApiProvider.CUSTOM) tool.getJSONObject("function").getString("name") else tool.getString("name")
        }
    }

    @Test
    fun `candidates reach a real card after early stop past the old limit and at the current limit`() {
        for (provider in providers) for (rounds in listOf(1, 6, ToolPhase.MAX_ROUNDS)) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            val search = response(provider, tool = "search_tracks")
            val ready = response(provider, "已选好 #1，卡片还未提交。")
            val card = response(provider, tool = "propose_playlist", args = """{"title":"推荐","track_indices":[1]}""", id = "card1")
            val replies = List(rounds) { search } + (if (rounds < ToolPhase.MAX_ROUNDS) listOf(ready) else emptyList()) + listOf(card, response(provider, "卡片已生成。"))
            val requests = serve(replies) { port ->
                assertEquals("卡片已生成。", complete(provider, port, "选一首歌并生成推荐歌单", proposals, played))
                assertEquals(listOf("Song"), proposals.single().tracks.map { it.item.title }, "$provider/$rounds must actually submit the card")
                assertTrue(played.isEmpty())
            }
            assertEquals(replies.size, requests.size)
            requests.take(rounds).forEach { request ->
                assertTrue("search_tracks" in names(provider, request), "普通工具阶段必须能继续查询：$provider/$rounds")
            }
            if (rounds < ToolPhase.MAX_ROUNDS) {
                assertTrue("search_tracks" in names(provider, requests[rounds]), "旧六轮边界不能提前进入受限收尾")
            }
            assertEquals(listOf("propose_playlist"), names(provider, requests[requests.lastIndex - 1]))
            if (provider == ApiProvider.CUSTOM) assertEquals("none", requests.last().getString("tool_choice"))
            else assertFalse(requests.last().has("tools"))
            assertTrue(requests.last().toString().contains("card1"), "最终回复必须收到真实卡片工具结果")
        }
    }

    @Test
    fun `completion cannot execute unrelated playback tools or fabricate a card with invalid indices`() {
        for (provider in providers) for ((tool, args) in listOf(
            "control_playback" to """{"action":"play"}""",
            "propose_playlist" to """{"title":"错误编号","track_indices":[999]}""")) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            val replies = listOf(response(provider, tool = "search_tracks"), response(provider, "就绪。"),
                response(provider, tool = tool, args = args, id = "rejected"), response(provider, "未能生成卡片。"))
            val requests = serve(replies) { port ->
                assertEquals("未能生成卡片。", complete(provider, port, "帮我选歌", proposals, played))
                assertTrue(proposals.isEmpty())
                assertTrue(played.isEmpty(), "受限收尾不能操作播放器")
            }
            assertEquals(listOf("propose_playlist"), names(provider, requests[2]))
            assertTrue(requests.last().toString().contains("rejected"), "拒绝结果仍需回传原工具 ID")
        }
    }

    @Test
    fun `a library question can complete without creating an unsolicited playlist`() {
        for (provider in providers) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            val replies = listOf(response(provider, tool = "search_tracks"), response(provider, "查询完成。"),
                response(provider), response(provider, "曲库中有这首歌。"))
            val requests = serve(replies) { port ->
                assertEquals("曲库中有这首歌。", complete(provider, port, "曲库里有没有 Song？只回答问题", proposals, played))
                assertTrue(proposals.isEmpty())
                assertTrue(played.isEmpty())
            }
            assertEquals(listOf("propose_playlist"), names(provider, requests[2]))
            assertFalse(requests[2].toString().contains("\"tool_choice\":\"required\""))
        }
    }

    @Test
    fun `an already submitted playlist does not trigger another completion or repeat a host action`() {
        for (provider in providers) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            val replies = listOf(response(provider, tool = "propose_playlist", args = """{"title":"已提交","track_indices":[1]}"""),
                response(provider, "已经完成。"), response(provider, "请点击卡片播放。"))
            val requests = serve(replies) { port ->
                assertEquals("请点击卡片播放。", complete(provider, port, "生成歌单", proposals, played))
                assertEquals(1, proposals.size)
                assertTrue(played.isEmpty())
            }
            assertTrue(names(provider, requests[1]).size > 1, "已完成卡片不能进入受限收尾")
            assertFalse(requests.last().toString().contains(PLAYLIST_COMPLETION_CONTINUE))
        }
    }

    @Test
    fun `cancellation at the completion boundary prevents the card request and final answer`() {
        for (provider in providers) {
            val proposals = mutableListOf<PlaylistProposal>()
            val played = mutableListOf<String>()
            val cancellation = RequestCancellation()
            val replies = listOf(response(provider, tool = "search_tracks"), response(provider, "就绪。"))
            val requests = serve(replies) { port ->
                assertFailsWith<InterruptedException> {
                    complete(provider, port, "生成歌单", proposals, played, ConversationEvents(onStatus = {
                        if (it == "正在核对工具处理结果...") cancellation.signal().forEach { cancel -> cancel() }
                    }), cancellation)
                }
                assertTrue(proposals.isEmpty())
                assertTrue(played.isEmpty())
            }
            assertEquals(2, requests.size)
        }
    }
}
