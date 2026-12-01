package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AnthropicClientSupportTest {

    @Test
    fun `ApiProvider ANTHROPIC has expected defaults and endpoint resolution`() {
        val provider = ApiProvider.ANTHROPIC
        assertEquals("anthropic", provider.id)
        assertEquals("https://api.anthropic.com/v1", provider.defaultBaseUrl)
        assertEquals("claude-sonnet-5-5", provider.defaultModel)
        assertEquals(provider, ApiProvider.inferFromBaseUrl("https://api.anthropic.com/v1/"))

        val settings = AiSettings(
            providerId = provider.id,
            baseUrl = provider.defaultBaseUrl,
            apiKey = "sk-ant-test",
            model = provider.defaultModel,
            systemPrompt = "",
            defaultPlaylistCount = 15
        )
        assertTrue(settings.isAnthropic())
        assertEquals("https://api.anthropic.com/v1/messages", resolveAnthropicMessagesEndpoint("https://api.anthropic.com/v1"))
        assertEquals("https://api.anthropic.com/v1/messages", resolveAnthropicMessagesEndpoint("https://api.anthropic.com"))
        assertEquals("https://api.anthropic.com/v1/messages", resolveAnthropicMessagesEndpoint("https://api.anthropic.com/v1/messages"))
        assertEquals("https://api.anthropic.com/v1/models", resolveAnthropicModelsEndpoint("https://api.anthropic.com/v1"))
        assertEquals("https://api.anthropic.com/v1/models", resolveAnthropicModelsEndpoint("https://api.anthropic.com/v1/messages"))
    }

    @Test
    fun `convertToolsToAnthropicFormat maps parameters to input_schema`() {
        val library = LibraryService(permissionChecker = { true }, tracksLoader = { emptyList() })
        val openAiSchema = AuraToolRegistry(library).buildChatCompletionToolsSchema()
        val anthropicTools = convertToolsToAnthropicFormat(openAiSchema)

        assertEquals(openAiSchema.length(), anthropicTools.length())
        val first = anthropicTools.getJSONObject(0)
        assertEquals("get_library_summary", first.getString("name"))
        assertTrue(first.has("input_schema"))
        assertEquals("object", first.getJSONObject("input_schema").getString("type"))
    }

    @Test
    fun `buildAnthropicInitialMessages enforces user-first alternating roles`() {
        val history = listOf(
            JSONObject().put("role", "assistant").put("content", "orphaned welcome"),
            JSONObject().put("role", "user").put("content", "第一句"),
            JSONObject().put("role", "user").put("content", "补充一句"),
            JSONObject().put("role", "assistant").put("content", "收到")
        )
        val built = buildAnthropicInitialMessages(history, "再推荐几首")
        assertEquals(3, built.size)
        assertEquals("user", built[0].getString("role"))
        assertTrue(built[0].getString("content").contains("第一句"))
        assertTrue(built[0].getString("content").contains("补充一句"))
        assertEquals("assistant", built[1].getString("role"))
        assertEquals("user", built[2].getString("role"))
        assertEquals("再推荐几首", built[2].getString("content"))
    }

    @Test
    fun `AnthropicSseAccumulator captures thinking, text, and tool_use deltas`() {
        val acc = AnthropicSseAccumulator()
        val textDeltas = mutableListOf<String>()
        val thinkingDeltas = mutableListOf<String>()
        var sawThinkingHook = false

        acc.acceptDataLine(
            JSONObject()
                .put("type", "content_block_start")
                .put("index", 0)
                .put("content_block", JSONObject().put("type", "thinking").put("thinking", ""))
                .toString(),
            onDelta = textDeltas::add,
            onReasoning = { sawThinkingHook = true },
            onReasoningDelta = thinkingDeltas::add
        )
        acc.acceptDataLine(
            JSONObject()
                .put("type", "content_block_delta")
                .put("index", 0)
                .put("delta", JSONObject().put("type", "thinking_delta").put("thinking", "先看看曲库风格"))
                .toString(),
            onDelta = textDeltas::add,
            onReasoning = { sawThinkingHook = true },
            onReasoningDelta = thinkingDeltas::add
        )
        acc.acceptDataLine(
            JSONObject()
                .put("type", "content_block_start")
                .put("index", 1)
                .put("content_block", JSONObject().put("type", "text").put("text", ""))
                .toString(),
            onDelta = textDeltas::add,
            onReasoningDelta = thinkingDeltas::add
        )
        acc.acceptDataLine(
            JSONObject()
                .put("type", "content_block_delta")
                .put("index", 1)
                .put("delta", JSONObject().put("type", "text_delta").put("text", "为你挑好了！"))
                .toString(),
            onDelta = textDeltas::add,
            onReasoningDelta = thinkingDeltas::add
        )
        acc.acceptDataLine(
            JSONObject()
                .put("type", "content_block_start")
                .put("index", 2)
                .put(
                    "content_block",
                    JSONObject()
                        .put("type", "tool_use")
                        .put("id", "toolu_1")
                        .put("name", "search_tracks")
                        .put("input", JSONObject())
                )
                .toString(),
            onDelta = textDeltas::add
        )
        acc.acceptDataLine(
            JSONObject()
                .put("type", "content_block_delta")
                .put("index", 2)
                .put("delta", JSONObject().put("type", "input_json_delta").put("partial_json", "{\"genre\":\"Rock\"}"))
                .toString(),
            onDelta = textDeltas::add
        )
        val stopped = acc.acceptDataLine(JSONObject().put("type", "message_stop").toString(), onDelta = textDeltas::add)

        assertTrue(stopped)
        assertTrue(sawThinkingHook)
        val res = acc.build()
        assertEquals("先看看曲库风格", res.reasoning)
        assertEquals("为你挑好了！", res.content)
        assertEquals(1, res.toolUses.size)
        assertEquals("search_tracks", res.toolUses[0].name)
        assertEquals("{\"genre\":\"Rock\"}", res.toolUses[0].inputJson)
    }

    @Test
    fun `AnthropicSseAccumulator throws on error event and Chat and Responses accumulators capture reasoning deltas`() {
        val anthropic = AnthropicSseAccumulator()
        assertFailsWith<IllegalStateException> {
            anthropic.acceptDataLine(
                JSONObject()
                    .put("type", "error")
                    .put("error", JSONObject().put("message", "invalid x-api-key"))
                    .toString(),
                onDelta = {}
            )
        }

        // Chat Completions reasoning_content capture
        val chatAcc = SseAccumulator()
        val chatReason = StringBuilder()
        chatAcc.acceptDataLine(
            JSONObject().put(
                "choices",
                JSONArray().put(
                    JSONObject().put(
                        "delta",
                        JSONObject().put("reasoning_content", "深度思考步骤1").put("content", "正文")
                    )
                )
            ).toString(),
            onDelta = {},
            onReasoningDelta = { chatReason.append(it) }
        )
        assertEquals("深度思考步骤1", chatReason.toString())
        assertEquals("深度思考步骤1", chatAcc.build().reasoning)

        // OpenAI Responses API reasoning summary delta capture
        val respAcc = ResponsesSseAccumulator()
        val respReason = StringBuilder()
        respAcc.acceptDataLine(
            JSONObject()
                .put("type", "response.reasoning_summary_text.delta")
                .put("delta", "分析用户最近常听")
                .toString(),
            onDelta = {},
            onReasoningDelta = { respReason.append(it) }
        )
        assertEquals("分析用户最近常听", respReason.toString())
        assertEquals("分析用户最近常听", respAcc.build().reasoning)
    }

    @Test
    fun `reasoning effort maps cleanly across Chat Completions, Responses, and Anthropic payloads`() {
        val chatBody = JSONObject()
        OpenAiClient.applyChatCompletionReasoningEffort(chatBody, ReasoningEffort.DEFAULT)
        assertTrue(!chatBody.has("reasoning_effort"))
        OpenAiClient.applyChatCompletionReasoningEffort(chatBody, ReasoningEffort.HIGH)
        assertEquals("high", chatBody.getString("reasoning_effort"))
        OpenAiClient.applyChatCompletionReasoningEffort(chatBody, ReasoningEffort.OFF)
        assertEquals("none", chatBody.getString("reasoning_effort"))

        val respBody = JSONObject()
        applyResponsesReasoningEffort(respBody, ReasoningEffort.MEDIUM)
        assertEquals("medium", respBody.getJSONObject("reasoning").getString("effort"))

        val claudeBody = JSONObject().put("max_tokens", 4096)
        applyAnthropicThinking(claudeBody, ReasoningEffort.HIGH)
        assertEquals("enabled", claudeBody.getJSONObject("thinking").getString("type"))
        assertEquals(12288, claudeBody.getJSONObject("thinking").getInt("budget_tokens"))
        assertTrue(claudeBody.getInt("max_tokens") > 12288)

        val claudeOff = JSONObject().put("max_tokens", 4096)
        applyAnthropicThinking(claudeOff, ReasoningEffort.OFF)
        assertEquals("disabled", claudeOff.getJSONObject("thinking").getString("type"))
    }
}
