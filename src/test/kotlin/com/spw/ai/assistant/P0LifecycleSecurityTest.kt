package com.spw.ai.assistant

import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class P0LifecycleSecurityTest {
    @Test
    fun `OAuth result page treats arbitrary error text as text`() {
        val service = ChatGptAuthService(TestWorkspace.directory("oauth-html-"))
        val html = service.buildBrowserHtml(false, "<title>&\"'", "<img src=x onerror=alert(1)><script>x</script>")
        assertFalse(html.contains("<img"))
        assertFalse(html.contains("<script"))
        assertTrue(html.contains("&lt;img"))
        assertTrue(html.contains("&amp;&quot;&#39;"))
    }

    @Test
    fun `wrong-state error callback cannot end authorization and response is not cacheable`() {
        ServerSocket(0, 10, InetAddress.getLoopbackAddress()).use { server ->
            val service = ChatGptAuthService(TestWorkspace.directory("oauth-state-"))
            val result = CompletableFuture.supplyAsync { service.awaitLoopbackCallback(server, "expected", 5000) }
            fun request(query: String): String = Socket("127.0.0.1", server.localPort).use { socket ->
                socket.soTimeout = 3000
                socket.getOutputStream().apply {
                    write("GET /callback?$query HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
                    flush()
                }
                socket.getInputStream().readAllBytes().toString(Charsets.UTF_8)
            }
            val invalid = request("state=wrong&error=denied&error_description=%3Cscript%3E")
            assertTrue(invalid.contains("400 Bad Request"))
            assertTrue(invalid.contains("Cache-Control: no-store"))
            assertTrue(invalid.contains("Content-Security-Policy: default-src 'none'"))
            assertFalse(result.isDone)
            assertFalse(invalid.contains("<script>"))
            assertTrue(request("state=expected&code=literal+plus&issued_client_id=oaiapp_fixture").contains("200 OK"))
            assertEquals("literal+plus", result.get(5, TimeUnit.SECONDS).code)
        }
    }

    @Test
    fun `Hook returned after unload is released instead of registered`() {
        val hooks = HookLifetime()
        val entered = CountDownLatch(1)
        val releaseInstaller = CountDownLatch(1)
        val releases = AtomicInteger()
        val state = AtomicInteger()
        val pending = CompletableFuture.supplyAsync {
            entered.countDown()
            check(releaseInstaller.await(3, TimeUnit.SECONDS))
            hooks.add({ releases.incrementAndGet() }) { state.incrementAndGet() }
        }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        hooks.close()
        releaseInstaller.countDown()
        assertFalse(pending.get(3, TimeUnit.SECONDS))
        assertEquals(1, releases.get())
        assertEquals(0, state.get())
        hooks.close()
        assertEquals(1, releases.get())
    }

    @Test
    fun `all owned Hooks are released even if one unhook throws`() {
        val hooks = HookLifetime()
        var released = 0
        hooks.add({ released++ })
        hooks.add({ error("fixture") })
        assertFailsWith<IllegalStateException> { hooks.close() }
        assertEquals(1, released)
        assertFalse(hooks.commit { error("closed") })
    }

    @Test
    fun `terminal Bridge close rejects delayed initialization and preserves a newer discovery owner`() {
        val directory = TestWorkspace.directory("bridge-lifetime-")
        val library = testLibrary({ true }, { emptyList() })
        val registry = AuraToolRegistry(library)
        fun bridge() = LocalBridgeServer({ registry }, library, { JSONObject() }, { error("unused") }, directory, 0)
        val old = bridge()
        val newer = bridge()
        try {
            old.start().getOrThrow()
            val port = newer.start().getOrThrow()
            old.close()
            assertTrue(old.start().isFailure)
            assertTrue(old.configure(true, true).isFailure)
            assertFalse(old.isRunning)
            assertEquals(port, LocalDataStore.readJsonObject(newer.discoveryFile)!!.getInt("port"))
            assertTrue(newer.isRunning)
        } finally { old.close(); newer.close(); registry.close() }
    }

    class ThemeFixture {
        var value = 1
        fun dynamic() = value
    }

    @Test
    fun `theme member cache reuses discovery while reading fresh values`() {
        val type = ThemeFixture::class.java
        val fixture = ThemeFixture()
        val first = type.hostThemeMethod("dynamic")
        repeat(100) { assertSame(first, type.hostThemeMethod("dynamic")) }
        assertEquals(1, first.invoke(fixture))
        fixture.value = 2
        assertEquals(2, type.hostThemeMethod("dynamic").invoke(fixture))
        assertFailsWith<NoSuchMethodException> { type.hostThemeMethod("notPresent") }
        assertEquals(2, type.hostThemeMethod("dynamic").invoke(fixture))
    }
}
