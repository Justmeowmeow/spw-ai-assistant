package com.spw.ai.assistant

import org.json.JSONObject
import java.nio.file.Files
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class P1StorageProbeTest {
    @Test
    fun `existing Windows sharing refusal is detected without changing file data`() {
        val path = TestWorkspace.directory("metadata-sharing-").resolve("disposable.flac")
        val bytes = ByteArray(4096) { (it % 251).toByte() }
        Files.write(path, bytes)
        assertTrue(metadataWriteAccessAvailable(path))
        if (System.getProperty("os.name").startsWith("Windows")) {
            FileChannel.open(path, StandardOpenOption.READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_WRITE).use {
                assertFalse(metadataWriteAccessAvailable(path))
            }
        }
        assertContentEquals(bytes, Files.readAllBytes(path))
        assertTrue(metadataWriteAccessAvailable(path))
    }

    @Test
    fun `measure synthetic cover history through the actual persistence path`() {
        val directory = TestWorkspace.directory("cover-history-measure-")
        val image = java.awt.image.BufferedImage(256, 256, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val random = java.util.Random(42)
        for (y in 0 until 256) for (x in 0 until 256) image.setRGB(x, y, random.nextInt(0x1000000))
        val png = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(image, "png", it) }.toByteArray()
        image.flush()
        val preview = Base64.getEncoder().encodeToString(png)
        val report = StringBuilder("previews,jsonBytes,serializeMs,writeMs,loadMs,residentBase64Chars\n")
        for (count in listOf(1, 20, 80)) {
            var jsonBytes = 0
            var writeNs = 0L
            val access = object : JsonFileAccess {
                override fun read(path: java.nio.file.Path): String? = NioJsonFileAccess.read(path)
                override fun writeAtomic(path: java.nio.file.Path, content: String) {
                    jsonBytes = content.toByteArray().size
                    val begin = System.nanoTime()
                    NioJsonFileAccess.writeAtomic(path, content)
                    writeNs = System.nanoTime() - begin
                }
            }
            val store = LocalDataStore(directory.resolve("n$count"), access)
            val messages = (0 until count).map { index ->
                ChatDisplayMessage("Aura", "合成预览 $index", "assistant", pendingActions = listOf(
                    PendingHostAction(toolName = "set_cover", title = "封面", summary = "合成样本", argsJson = "{}", coverPreview = preview)
                ))
            }
            val start = System.nanoTime()
            store.saveChatSessions(ChatSessionsState("sample", listOf(ChatSession("sample", "合成样本", 1, emptyList(), messages))))
            val totalNs = System.nanoTime() - start
            val loadStart = System.nanoTime()
            val loaded = store.loadChatSessions().activeSession()!!.displayMessages
            val loadNs = System.nanoTime() - loadStart
            val residentChars = loaded.sumOf { it.pendingActions.single().coverPreview.length }
            report.append("$count,$jsonBytes,${(totalNs - writeNs) / 1e6},${writeNs / 1e6},${loadNs / 1e6},$residentChars\n")
            assertTrue(loaded.all { it.pendingActions.single().coverPreview.isEmpty() && it.pendingActions.single().coverPreviewReference.isNotEmpty() })
            assertTrue(loaded.all { store.loadCoverPreview(it.pendingActions.single()) == preview })
            assertTrue(store.storageWarnings().isEmpty())
        }
        Files.writeString(directory.resolve("measurement.csv"), report)
        println("Cover history measurement: $directory\n$report")
    }
}
