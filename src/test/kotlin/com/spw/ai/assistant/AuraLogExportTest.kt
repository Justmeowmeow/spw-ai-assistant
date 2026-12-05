package com.spw.ai.assistant

import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.*

class AuraLogExportTest {
    private val now = Instant.parse("2026-12-05T06:00:00Z")

    @Test
    fun `buffer retains recent entries with timestamps and reports discarded records`() {
        val buffer = AuraLogBuffer(maxEntries = 2, now = { now })
        buffer.append("[Aura] first")
        buffer.append("[Aura] 第二条")
        val oldSnapshot = buffer.snapshot()
        buffer.append("[Aura] third")
        assertEquals(listOf("$now [Aura] 第二条", "$now [Aura] third"), buffer.snapshot().entries)
        assertEquals(1L, buffer.snapshot().discarded)
        assertEquals(listOf("$now [Aura] first", "$now [Aura] 第二条"), oldSnapshot.entries)
    }

    @Test
    fun `buffer bounds UTF8 bytes and rejects oversized entries without losing recent records`() {
        val buffer = AuraLogBuffer(maxBytes = 100, now = { now })
        buffer.append("[Aura] 第一条")
        buffer.append("[Aura] 第二条")
        buffer.append("敏感内容不作为测试数据".repeat(100))
        assertTrue(buffer.snapshot().entries.sumOf { it.toByteArray(Charsets.UTF_8).size + 1 } <= 100)
        assertTrue(buffer.snapshot().entries.last().endsWith("第二条"))
        assertTrue(buffer.snapshot().discarded >= 1)
    }

    @Test
    fun `concurrent recording produces complete snapshots within the entry bound`() {
        val buffer = AuraLogBuffer(maxEntries = 50, now = { now })
        val tasks = (1..4).map { writer ->
            CompletableFuture.runAsync {
                repeat(100) { buffer.append("[Aura] writer=$writer entry=$it") }
            }
        }
        tasks.forEach { it.get(5, TimeUnit.SECONDS) }
        val snapshot = buffer.snapshot()
        assertEquals(50, snapshot.entries.size)
        assertEquals(350L, snapshot.discarded)
        assertTrue(snapshot.entries.all { it.matches(Regex("$now \\[Aura] writer=[1-4] entry=\\d+")) })
    }

    @Test
    fun `warnings exclude exception messages stack traces and suppressed details`() {
        val failure = IllegalStateException("PRIVATE_API_KEY PRIVATE_PROMPT C:/private/file", IOException("PRIVATE_TOKEN"))
        failure.addSuppressed(IOException("PRIVATE_SUPPRESSED"))
        AuraLog.warn("log-export-privacy-fixture", failure)
        val line = AuraLog.snapshot().entries.last { it.contains("log-export-privacy-fixture") }
        assertTrue(line.contains("IllegalStateException <- IOException"))
        assertFalse(line.contains("PRIVATE_"))
        assertFalse(line.contains("C:/private"))
        assertFalse(line.contains("AuraLogExportTest.kt"))
    }

    @Test
    fun `export writes UTF8 snapshot before revealing the file and never reads configuration`() {
        val root = TestWorkspace.directory("aura-log-export")
        Files.writeString(root.resolve("presets.json"), "PRIVATE_CONFIG_KEY")
        val directory = root.resolve("日志目录 with spaces, &")
        var revealed = false
        val result = AuraLogExport.export(directory, AuraLogSnapshot(listOf("$now [Aura] 测试诊断"), 3), now) { file ->
            val content = Files.readString(file)
            assertTrue(content.contains("测试诊断"))
            assertTrue(content.contains("已淘汰记录: 3"))
            assertFalse(content.contains("PRIVATE_CONFIG_KEY"))
            assertFalse(content.contains(root.toString()))
            revealed = true
        }
        assertTrue(revealed)
        assertNull(result.revealFailure)
        assertEquals(directory.toAbsolutePath().normalize(), result.file.parent)
        assertTrue(result.file.fileName.toString().matches(Regex("Aura-${Regex.escape(BuildInfo.VERSION)}-\\d{8}-\\d{6}-\\d{3}\\.log")))
        val original = Files.readString(result.file)
        val second = AuraLogExport.export(directory, AuraLogSnapshot(emptyList(), 0), now) {}
        assertNotEquals(result.file, second.file)
        assertEquals(result.file.fileName.toString().removeSuffix(".log") + "-1.log", second.file.fileName.toString())
        assertEquals(original, Files.readString(result.file))
        assertTrue(Files.readString(second.file).contains("暂无 Aura 运行记录"))
    }

    @Test
    fun `failed file manager launch preserves the successful export`() {
        val directory = TestWorkspace.directory("aura-log-reveal-failure")
        val failure = IOException("PRIVATE_PROCESS_ERROR")
        val result = AuraLogExport.export(directory, AuraLogSnapshot(listOf("[Aura] fixture"), 0), now) { throw failure }
        assertSame(failure, result.revealFailure)
        assertTrue(Files.readString(result.file).contains("[Aura] fixture"))
        assertFalse(Files.readString(result.file).contains("PRIVATE_PROCESS_ERROR"))
    }

    @Test
    fun `write failure does not launch file manager or overwrite an existing file`() {
        val directory = TestWorkspace.directory("aura-log-write-failure").resolve("not-a-directory")
        Files.writeString(directory, "keep this file")
        var revealed = false
        assertFailsWith<IOException> {
            AuraLogExport.export(directory, AuraLogSnapshot(emptyList(), 0), now) { revealed = true }
        }
        assertFalse(revealed)
        assertEquals("keep this file", Files.readString(directory))
    }

    @Test
    fun `unsupported file location preserves the log for manual copying`() {
        val directory = TestWorkspace.directory("aura-log-unsupported-reveal")
        val failure = UnsupportedOperationException("not supported in fixture")
        val result = AuraLogExport.export(directory, AuraLogSnapshot(listOf("[Aura] fixture"), 0), now) { throw failure }
        assertSame(failure, result.revealFailure)
        assertTrue(Files.exists(result.file))
    }
}
