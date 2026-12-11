package com.spw.ai.assistant

import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatGptAuthServiceTest {

    @Test
    fun `first time authorize url uses dynamic_agent_client and required SIWC scopes`() {
        val dir = TestWorkspace.directory("aura-siwc-test")
        try {
            val service = ChatGptAuthService(dir)
            val state = service.loadState()
            assertTrue(state.extAgentHostId.startsWith("urn:uuid:"))
            assertFalse(state.isSignedIn())

            val url = service.buildAuthorizeUrl(
                existingClientId = "",
                extAgentHostId = state.extAgentHostId,
                redirectUri = "http://127.0.0.1:41234/callback",
                state = "st123",
                nonce = "nc456",
                codeChallenge = "ch789"
            )
            assertTrue(url.startsWith(ChatGptAuthService.AUTHORIZE_ENDPOINT + "?"))
            val params = ChatGptAuthService.parseQueryParams(url.substringAfter('?'))
            assertEquals("dynamic_agent_client", params["client_id"])
            assertEquals("code", params["response_type"])
            assertEquals("S256", params["code_challenge_method"])
            assertEquals("ch789", params["code_challenge"])
            assertEquals("https://api.openai.com/v1", params["resource"])
            assertEquals(ChatGptAuthService.AGENT_NAME_HINT, params["agent_name_hint"])
            assertEquals(state.extAgentHostId, params["ext_agent_host_id"])
            assertTrue(params["scope"].orEmpty().contains("chatgpt.tokens.use.direct"))
            assertTrue(params["scope"].orEmpty().contains("offline_access"))
        } finally {
            TestWorkspace.retain(dir)
        }
    }

    @Test
    fun `subsequent authorize url reuses persisted issued client_id`() {
        val dir = TestWorkspace.directory("aura-siwc-reuse")
        try {
            val service = ChatGptAuthService(dir)
            val url = service.buildAuthorizeUrl(
                existingClientId = "oaiapp_123456",
                extAgentHostId = "urn:uuid:test-host",
                redirectUri = "http://127.0.0.1:50000/callback",
                state = "s",
                nonce = "n",
                codeChallenge = "c"
            )
            val params = ChatGptAuthService.parseQueryParams(url.substringAfter('?'))
            assertEquals("oaiapp_123456", params["client_id"])
            assertEquals(null, params["agent_name_hint"])
            assertEquals(
                "oaiapp_from_issued",
                ChatGptAuthService.extractIssuedClientId(
                    mapOf("issued_client_id" to "oaiapp_from_issued", "client_id" to "oaiapp_fallback")
                )
            )
            assertEquals(
                "oaiapp_fallback",
                ChatGptAuthService.extractIssuedClientId(mapOf("client_id" to "oaiapp_fallback"))
            )
        } finally {
            TestWorkspace.retain(dir)
        }
    }

    @Test
    fun `mergeTokenResponse persists rotated tokens and decodes id_token profile`() {
        val dir = TestWorkspace.directory("aura-siwc-token")
        try {
            val service = ChatGptAuthService(dir)
            val initial = service.loadState()

            val header = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("""{"alg":"RS256"}""".toByteArray(StandardCharsets.UTF_8))
            val payload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(
                    """{"email":"alice@example.com","name":"Alice","aud":"oaiapp_abc999"}"""
                        .toByteArray(StandardCharsets.UTF_8)
                )
            val fakeIdToken = "$header.$payload.sig"

            val tokenJson = JSONObject()
                .put("access_token", "at_1")
                .put("refresh_token", "rt_1")
                .put("id_token", fakeIdToken)
                .put("expires_in", 3600)

            val merged = service.mergeTokenResponse(initial, "oaiapp_abc999", tokenJson)
            service.saveState(merged)

            val reloaded = ChatGptAuthService(dir).loadState()
            assertTrue(reloaded.isSignedIn())
            assertEquals(initial.extAgentHostId, reloaded.extAgentHostId)
            assertEquals("oaiapp_abc999", reloaded.clientId)
            assertEquals("alice@example.com", reloaded.accountEmail)
            assertEquals("Alice (alice@example.com)", reloaded.displayAccount())

            val afterSignOut = service.signOut(resetClientRegistration = false)
            assertFalse(afterSignOut.isSignedIn())
            assertEquals(initial.extAgentHostId, afterSignOut.extAgentHostId)
            assertEquals("oaiapp_abc999", afterSignOut.clientId)
        } finally {
            TestWorkspace.retain(dir)
        }
    }

    @Test
    fun `parseModelIds supports OpenAI SIWC models slug with visibility list`() {
        val client = OpenAiClient(testLibrary(permissionChecker = { true }, tracksLoader = { emptyList() }))
        val raw = """
            {
              "models": [
                {"slug": "gpt-5.4", "visibility": "list", "display_name": "GPT-5.4"},
                {"slug": "gpt-5.2-mini", "visibility": "list", "display_name": "GPT-5.2 Mini"},
                {"slug": "internal-hidden", "visibility": "hide", "display_name": "Hidden"}
              ]
            }
        """.trimIndent()
        assertEquals(listOf("gpt-5.2-mini", "gpt-5.4"), client.parseModelIds(raw))
    }

    @Test
    fun `ResponsesSseAccumulator assembles text deltas and streamed function calls`() {
        val acc = ResponsesSseAccumulator()
        val streamed = StringBuilder()
        var reasoningTriggered = false

        acc.acceptDataLine(
            """{"type":"response.reasoning_summary_text.delta","delta":"thinking"}""",
            onDelta = { streamed.append(it) },
            onReasoning = { reasoningTriggered = true }
        )
        acc.acceptDataLine(
            """{"type":"response.output_text.delta","delta":"你好，"}""",
            onDelta = { streamed.append(it) }
        )
        acc.acceptDataLine(
            """{"type":"response.output_text.delta","delta":"Aura！"}""",
            onDelta = { streamed.append(it) }
        )
        acc.acceptDataLine(
            """{"type":"response.output_item.added","output_index":1,"item":{"id":"fc_1","type":"function_call","call_id":"call_42","name":"search_tracks","arguments":""}}""",
            onDelta = {}
        )
        acc.acceptDataLine(
            """{"type":"response.function_call_arguments.delta","output_index":1,"item_id":"fc_1","delta":"{\"query\":\"周杰伦\"}"}""",
            onDelta = {}
        )
        val done = acc.acceptDataLine("""{"type":"response.completed"}""", onDelta = {})

        assertTrue(done)
        assertTrue(reasoningTriggered)
        val result = acc.build()
        assertEquals("你好，Aura！", result.content)
        assertEquals("你好，Aura！", streamed.toString())
        assertEquals(1, result.functionCalls.size)
        assertEquals("call_42", result.functionCalls[0].callId)
        assertEquals("search_tracks", result.functionCalls[0].name)
        assertEquals("""{"query":"周杰伦"}""", result.functionCalls[0].arguments)
    }

    @Test
    fun `CHATGPT_SUBSCRIPTION provider does not require manual api key`() {
        val settings = AiSettings(
            providerId = ApiProvider.CHATGPT_SUBSCRIPTION.id,
            baseUrl = "https://api.openai.com/v1",
            apiKey = "",
            model = "gpt-5.2",
            systemPrompt = "",
            defaultPlaylistCount = 15
        )
        assertTrue(settings.isChatGptSubscription())
        assertFalse(settings.requiresApiKey())
        assertEquals("https://api.openai.com/v1", settings.effectiveBaseUrl())
    }

    @Test
    fun `update check parses release tag from redirect location and compares semver`() {
        assertEquals(
            "v1.2.1",
            AiAssistantPlugin.extractTagFromReleaseLocation("https://github.com/Justmeowmeow/spw-ai-assistant/releases/tag/v1.2.1")
        )
        assertTrue(AiAssistantPlugin.isRemoteNewer("v1.2.2", "1.2.1"))
        assertTrue(AiAssistantPlugin.isRemoteNewer("v1.2.1", "1.2.1-beta.1"))
        assertFalse(AiAssistantPlugin.isRemoteNewer("v1.2.1", "1.2.1"))
        assertFalse(AiAssistantPlugin.isRemoteNewer("v1.2.0-beta.1", "1.2.1"))
        assertTrue(ChatGptAuthService.hasDirectPlanUsageScope("openid profile email chatgpt.tokens.use.direct"))
        assertTrue(ChatGptAuthService.hasDirectPlanUsageScope("openid+chatgpt.tokens.use.direct"))
        assertTrue(ChatGptAuthService.hasDirectPlanUsageScope("openid+profile+email+offline_access+chatgpt.tokens.use.direct"))
        assertFalse(ChatGptAuthService.hasDirectPlanUsageScope("openid profile email offline_access"))
        assertFalse(ChatGptAuthService.hasDirectPlanUsageScope("openid+profile+email+offline_access"))
        assertFalse(ChatGptAuthService.hasDirectPlanUsageScope("openid+chatgpt.tokens.use.direct.extra"))
    }

    @Test
    fun `loopback callback accepts plus-separated scopes preserves literal plus in code and defers final scope check to token response`() {
        val dir = TestWorkspace.directory("aura-siwc-plus-scope-")
        try {
            val service = ChatGptAuthService(dir)
            val base = service.loadState()

            fun invokeCallback(query: String): Pair<String, ChatGptAuthService.CallbackPayload> {
                ServerSocket(0, 10, InetAddress.getLoopbackAddress()).use { server ->
                    val future = CompletableFuture.supplyAsync { service.awaitLoopbackCallback(server, "st_ok", 5000) }
                    val rawResponse = Socket("127.0.0.1", server.localPort).use { socket ->
                        socket.soTimeout = 3000
                        socket.getOutputStream().apply {
                            write("GET /callback?$query HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                            flush()
                        }
                        socket.getInputStream().readAllBytes().toString(StandardCharsets.UTF_8)
                    }
                    return rawResponse to future.get(5, TimeUnit.SECONDS)
                }
            }

            // Issue #2: 回调中以 '+' 分隔的 scope 不能误判权限缺失，同时保留 code 中的字面 '+'
            val (plusResp, plusPayload) = invokeCallback(
                "state=st_ok&code=auth+code+1&issued_client_id=oaiapp_1&scope=openid+chatgpt.tokens.use.direct"
            )
            assertTrue(plusResp.contains("200 OK"))
            assertEquals("auth+code+1", plusPayload.code)
            assertEquals("oaiapp_1", plusPayload.clientId)
            assertEquals("openid+chatgpt.tokens.use.direct", plusPayload.scope)

            // %20 分隔的 scope 同样通过
            val (pctResp, pctPayload) = invokeCallback(
                "state=st_ok&code=auth+code+2&issued_client_id=oaiapp_2&scope=openid%20chatgpt.tokens.use.direct"
            )
            assertTrue(pctResp.contains("200 OK"))
            assertEquals("auth+code+2", pctPayload.code)
            assertEquals("openid chatgpt.tokens.use.direct", pctPayload.scope)

            // 回调未带订阅权限时继续放行到令牌兑换，以令牌响应中的已授予 scope 为权威判定
            val (partialResp, partialPayload) = invokeCallback(
                "state=st_ok&code=auth+code+3&issued_client_id=oaiapp_3&scope=openid+profile"
            )
            assertTrue(partialResp.contains("200 OK"))
            assertEquals("openid+profile", partialPayload.scope)

            val grantedToken = JSONObject()
                .put("access_token", "at_granted")
                .put("refresh_token", "rt_granted")
                .put("scope", "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct")
                .put("expires_in", 3600)
            val mergedGranted = service.mergeTokenResponse(base, "oaiapp_3", grantedToken, callbackScope = partialPayload.scope)
            assertEquals("at_granted", mergedGranted.accessToken)

            // 令牌响应缺失 chatgpt.tokens.use.direct 时拒绝登录
            val deniedToken = JSONObject()
                .put("access_token", "at_denied")
                .put("scope", "openid profile email offline_access")
                .put("expires_in", 3600)
            assertFailsWith<IllegalStateException> {
                service.mergeTokenResponse(base, "oaiapp_3", deniedToken, callbackScope = plusPayload.scope)
            }

            // 令牌响应未返回 scope 字段时，回退检查回调 scope（支持 '+' 分隔）
            val noScopeToken = JSONObject()
                .put("access_token", "at_fallback")
                .put("expires_in", 3600)
            assertEquals("at_fallback", service.mergeTokenResponse(base, "oaiapp_1", noScopeToken, callbackScope = plusPayload.scope).accessToken)
            assertFailsWith<IllegalStateException> {
                service.mergeTokenResponse(base, "oaiapp_3", noScopeToken, callbackScope = partialPayload.scope)
            }
        } finally {
            TestWorkspace.retain(dir)
        }
    }
}
