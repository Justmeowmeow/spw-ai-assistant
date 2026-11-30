package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenAiClientTest {

    @Test
    fun `resolveEndpoint normalizes trailing slash and completions suffix`() {
        val client = OpenAiClient(LibraryService({ true }, { emptyList() }))
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            client.resolveEndpoint("https://api.openai.com/v1")
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            client.resolveEndpoint("https://api.openai.com/v1/")
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            client.resolveEndpoint("https://api.deepseek.com/v1/chat/completions")
        )
        assertEquals(
            "https://api.deepseek.com/v1/models",
            client.resolveModelsEndpoint("https://api.deepseek.com/v1")
        )
        assertEquals(
            "https://api.deepseek.com/v1/models",
            client.resolveModelsEndpoint("https://api.deepseek.com/v1/chat/completions")
        )
    }

    @Test
    fun `parseModelIds supports both OpenAI data array and Ollama models array`() {
        val client = OpenAiClient(LibraryService({ true }, { emptyList() }))
        val openaiJson = """{"data":[{"id":"gpt-4o-mini"},{"id":"gpt-4o"},{"id":"gpt-4o-mini"}]}"""
        assertEquals(listOf("gpt-4o", "gpt-4o-mini"), client.parseModelIds(openaiJson))

        val ollamaJson = """{"models":[{"name":"qwen2.5:7b"},{"name":"llama3.2:latest"}]}"""
        assertEquals(listOf("llama3.2:latest", "qwen2.5:7b"), client.parseModelIds(ollamaJson))
    }

    @Test
    fun `ApiProvider resolves baseUrl automatically and supports keyless Ollama`() {
        val deepseek = AiSettings(
            providerId = ApiProvider.DEEPSEEK.id,
            baseUrl = "",
            apiKey = "sk-123",
            model = "deepseek-chat",
            systemPrompt = "",
            exportDir = "",
            defaultPlaylistCount = 15
        )
        assertEquals("https://api.deepseek.com/v1", deepseek.effectiveBaseUrl())
        assertTrue(deepseek.requiresApiKey())

        val ollama = AiSettings(
            providerId = ApiProvider.OLLAMA.id,
            baseUrl = "",
            apiKey = "",
            model = "qwen2.5:7b",
            systemPrompt = "",
            exportDir = "",
            defaultPlaylistCount = 15
        )
        assertEquals("http://localhost:11434/v1", ollama.effectiveBaseUrl())
        assertFalse(ollama.requiresApiKey())
    }

    @Test
    fun `isLocalEndpoint detects localhost and loopback addresses`() {
        assertTrue(PluginConfig.isLocalEndpoint("http://localhost:11434/v1"))
        assertTrue(PluginConfig.isLocalEndpoint("http://127.0.0.1:8000/v1"))
        assertTrue(PluginConfig.isLocalEndpoint("http://[::1]:11434/v1"))
        assertFalse(PluginConfig.isLocalEndpoint("https://api.openai.com/v1"))
        assertFalse(PluginConfig.isLocalEndpoint("https://api.deepseek.com/v1"))
    }

    @Test
    fun `SseAccumulator streams text deltas and handles DONE`() {
        val acc = SseAccumulator()
        val deltas = mutableListOf<String>()

        assertFalse(acc.acceptDataLine("""{"choices":[{"delta":{"content":"你好"}}]}""", deltas::add))
        assertFalse(acc.acceptDataLine("""{"choices":[{"delta":{"content":"，音乐爱好者！"}}]}""", deltas::add))
        assertTrue(acc.acceptDataLine("[DONE]", deltas::add))

        val result = acc.build()
        assertEquals(listOf("你好", "，音乐爱好者！"), deltas)
        assertEquals("你好，音乐爱好者！", result.content)
        assertTrue(result.streamedText)
        assertNull(result.toolCalls)
    }

    @Test
    fun `SseAccumulator merges chunked tool_calls across SSE frames`() {
        val acc = SseAccumulator()
        val deltas = mutableListOf<String>()

        acc.acceptDataLine(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_abc","type":"function","function":{"name":"search_tracks","arguments":"{\"query\":"}}]}}]}""",
            deltas::add
        )
        acc.acceptDataLine(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"晴天\"}"}}]}}]}""",
            deltas::add
        )
        acc.acceptDataLine("[DONE]", deltas::add)

        val result = acc.build()
        assertTrue(deltas.isEmpty())
        assertFalse(result.streamedText)
        val calls = assertNotNull(result.toolCalls)
        assertEquals(1, calls.length())
        val first = calls.getJSONObject(0)
        assertEquals("call_abc", first.getString("id"))
        assertEquals("search_tracks", first.getJSONObject("function").getString("name"))
        assertEquals("""{"query":"晴天"}""", first.getJSONObject("function").getString("arguments"))
    }

    @Test
    fun `parseFallbackProposal extracts track indices from reply text`() {
        val service = LibraryService(
            permissionChecker = { true },
            tracksLoader = {
                listOf(
                    MediaItem("Song A", "Artist 1", "", "", "D:/a.mp3", "1", 2020, "Pop", 1, 180_000L, false, true),
                    MediaItem("Song B", "Artist 2", "", "", "D:/b.mp3", "2", 2021, "Rock", 2, 200_000L, true, true)
                )
            }
        )
        service.ensureLoaded()
        val client = OpenAiClient(service)

        val proposal = client.parseFallbackProposal("推荐这两首歌给你！\n[TRACKS: #2, 1, 99]")
        assertNotNull(proposal)
        assertEquals(listOf("Song B", "Song A"), proposal.tracks.map { it.item.title })
    }
}
