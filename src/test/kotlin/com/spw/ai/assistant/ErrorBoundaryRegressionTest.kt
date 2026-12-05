package com.spw.ai.assistant

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream
import java.lang.reflect.InvocationTargetException
import kotlin.test.*

class ErrorBoundaryRegressionTest {
    @Test
    fun `optional host calls diagnose known failures without exposing their messages`() {
        val captured = ByteArrayOutputStream()
        val original = System.out
        try {
            System.setOut(PrintStream(captured, true, Charsets.UTF_8))
            optionalHostCall("fixture host unavailable") { throw IllegalStateException("private-fixture-message") }
            optionalHostCall("fixture API incompatible") { throw NoSuchMethodError("private-fixture-message") }
        } finally {
            System.setOut(original)
        }
        val output = captured.toString(Charsets.UTF_8)
        assertTrue(output.contains("IllegalStateException"))
        assertTrue(output.contains("NoSuchMethodError"))
        assertFalse(output.contains("private-fixture-message"))
        assertFailsWith<NullPointerException> { optionalHostCall("fixture") { throw NullPointerException() } }
        assertFailsWith<AssertionError> { optionalHostCall("fixture") { throw AssertionError() } }
    }

    @Test
    fun `resource release tries every owner and propagates the fatal failure with other failures attached`() {
        val released = mutableListOf<Int>()
        val ordinary = IOException("fixture")
        val fatal = AssertionError("fixture")
        val caught = assertFailsWith<AssertionError> {
            releasePluginResources(
                "first" to {
                    released += 1
                    throw ordinary
                },
                "second" to {
                    released += 2
                    throw fatal
                },
                "last" to { released += 3 }
            )
        }
        assertEquals(listOf(1, 2, 3), released)
        assertSame(fatal, caught)
        assertEquals(listOf(ordinary), caught.suppressed.toList())
    }

    @Test
    fun `failed queue reads do not fabricate loop mode or zero tracks while a real empty queue remains valid`() {
        assertNull(readHostPlaybackStatus({ "Playing" }, { 1.25f }, { null }))
        val empty = readHostPlaybackStatus({ "Paused" }, { 1.25f }, {
            HostQueueSnapshot("Random", "随机播放", -1, emptyList())
        })
        assertNotNull(empty)
        assertEquals("Random", empty.modeName)
        assertEquals("随机播放", empty.modeLabel)
        assertEquals(1.25f, empty.playbackSpeed)
        assertEquals(0, empty.queueSize)
    }

    @Test
    fun `host read compatibility failures are unavailable but programming and fatal errors propagate`() {
        assertNull(readHostPlaybackStatus({ throw NoSuchMethodException() }, { 1f }, {
            HostQueueSnapshot("Circle", "列表循环", -1, emptyList())
        }))
        assertNull(playbackHostQuery<Unit>("fixture") { throw InvocationTargetException(IOException("fixture")) })
        assertNull(playbackHostQuery<Unit>("fixture") { throw NoClassDefFoundError("fixture") })
        assertFailsWith<IllegalArgumentException> {
            playbackHostQuery<Unit>("fixture") { throw InvocationTargetException(IllegalArgumentException("fixture")) }
        }
        assertFailsWith<AssertionError> { playbackHostQuery<Unit>("fixture") { throw AssertionError("fixture") } }
        assertFailsWith<AssertionError> {
            playbackHostQuery<Unit>("fixture") { throw InvocationTargetException(AssertionError("fixture")) }
        }
    }

    @Test
    fun `current playing reports unavailable host fields instead of silently omitting them`() {
        val library = testLibrary({ true }, { emptyList() })
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun readPlaybackStatus(): HostPlaybackStatus? = null
        }
        val registry = AuraToolRegistry(library, host)
        try {
            val result = registry.executeDirect("get_current_playing", JSONObject())
            assertTrue(result.message.contains("循环模式与倍速信息不可用"))
            assertFalse(result.message.contains("列表循环"))
            assertFalse(result.message.contains("0/0"))
        } finally {
            registry.close()
        }
    }

    @Test
    fun `playlist rename followed by a failed verification remains unknown without replaying the mutation`() {
        val library = testLibrary({ true }, { emptyList() })
        var writes = 0
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun updateNativePlaylist(playlistId: String, newTitle: String?, newDescription: String?): Result<HostPlaylistSummary> {
                writes++
                return Result.failure(IOException("fixture verification unavailable after write"))
            }
        }
        val registry = AuraToolRegistry(library, host)
        try {
            val result = registry.executeDirect("modify_playlist", JSONObject()
                .put("playlist_id", "fixture").put("action", "rename").put("title", "new title"))
            assertEquals(1, writes)
            assertFalse(result.ok)
            assertTrue(result.outcomeUnknown)
            assertTrue(result.message.contains("勿重复执行"))
            assertFalse(result.message.contains("0 首"))
        } finally {
            registry.close()
        }
    }

    @Test
    fun `cancelled queued account operations cannot start authorization or clear a saved session`() {
        val auth = ChatGptAuthService(TestWorkspace.directory("cancelled-auth-"))
        val signedIn = ChatGptAuthState("fixture", accessToken = "fixture-token")
        auth.saveState(signedIn)
        try {
            assertFailsWith<InterruptedException> { auth.signInInteractive(isCancelled = { true }) }
            assertFailsWith<InterruptedException> { auth.signOut(isCancelled = { true }) }
            assertEquals(signedIn, auth.loadState())
        } finally {
            auth.cancelPendingSignIn()
        }
    }
}
