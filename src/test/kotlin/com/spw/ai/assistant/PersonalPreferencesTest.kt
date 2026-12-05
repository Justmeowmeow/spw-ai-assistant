package com.spw.ai.assistant

import org.json.JSONObject
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class PersonalPreferencesTest {
    private class Access(var text: String? = null) : JsonFileAccess {
        var writes = 0
        var fail = false
        override fun read(path: Path): String? = text
        override fun writeAtomic(path: Path, content: String) {
            if (fail) throw IOException("fixture")
            text = content
            writes++
        }
    }

    @Test
    fun `missing memory reads without creating files and explicit edits survive restart`() {
        val dir = TestWorkspace.directory("personal-preferences")
        val file = dir.resolve("personal_preferences.json")
        val memory = PersonalPreferences.file(file)
        assertEquals(emptyList(), memory.load())
        assertFalse(Files.exists(file))
        val rules = memory.replace(emptyList(), listOf(" 工作时只推荐纯音乐 ", "标签保留艺术家原名", "工作时只推荐纯音乐", ""))
        assertEquals(listOf("工作时只推荐纯音乐", "标签保留艺术家原名"), rules)
        val next = PersonalPreferences.file(file)
        assertEquals(rules, next.load())
        next.replace(rules, listOf("工作时只推荐纯音乐"))
        assertEquals(listOf("工作时只推荐纯音乐"), memory.load())
        memory.replace(memory.load(), emptyList())
        assertEquals(emptyList(), PersonalPreferences.file(file).load())
        assertTrue(Files.exists(file), "忘记全部规则写合法空文档，不删除文件")
    }

    @Test
    fun `corrupt newer and invalid memory remains untouched`() {
        for (text in listOf("broken", "{\"schemaVersion\":2,\"rules\":[]}",
            "{\"schemaVersion\":1,\"rules\":[42]}", "{\"rules\":[\"\"]}")) {
            val access = Access(text)
            val memory = PersonalPreferences.file(Path.of("fixture-memory.json"), access)
            assertFailsWith<InvalidToolCall> { memory.load() }
            assertFailsWith<InvalidToolCall> { memory.replace(emptyList(), listOf("Rule")) }
            assertEquals(text, access.text)
            assertEquals(0, access.writes)
            assertNotNull(memory.warning())
        }
    }

    @Test
    fun `write failure and conflicts preserve current rules and can be retried after inspection`() {
        val access = Access()
        val memory = PersonalPreferences.file(Path.of("fixture-memory.json"), access)
        val before = memory.replace(emptyList(), listOf("原规则"))
        access.fail = true
        assertFailsWith<IOException> { memory.replace(before, listOf("新规则")) }
        assertEquals(before, memory.snapshot())
        access.fail = false
        memory.replace(before, listOf("外部修改"))
        assertFailsWith<InvalidToolCall> { memory.replace(before, listOf("覆盖")) }
        assertEquals(listOf("外部修改"), memory.load())
        for (bad in listOf(listOf("a".repeat(501)), listOf("a\u0000b"), (1..51).map(Int::toString), List(20) { "$it".padEnd(500, 'a') })) {
            assertFailsWith<InvalidToolCall> { memory.replace(memory.load(), bad) }
        }
    }

    @Test
    fun `conversation memory changes require original confirmation and snapshot registries share them`() {
        val library = testLibrary({ true }, { emptyList() })
        val memory = PersonalPreferences.inMemory()
        val registry = AuraToolRegistry(library, personalPreferences = memory)
        try {
            val remember = JSONObject().put("action", "remember").put("rule", "不要推荐 Live 版")
            val pending = registry.executeDirect("personal_preferences", remember).pendingAction!!
            assertEquals(emptyList(), memory.load())
            assertTrue(registry.confirmAction(pending.id).ok)
            assertTrue(registry.confirmAction(pending.id).ok)
            assertEquals(listOf("不要推荐 Live 版"), memory.load())
            val snapshot = registry.forSnapshot(library.snapshot())
            assertTrue(snapshot.executeDirect("personal_preferences", JSONObject().put("action", "list")).message.contains("不要推荐 Live 版"))
            val forgotten = snapshot.executeDirect("personal_preferences", JSONObject().put("action", "forget").put("rule", "不要推荐 Live 版")).pendingAction!!
            registry.cancelAction(forgotten.id)
            assertFalse(registry.confirmAction(forgotten.id).ok)
            assertEquals(listOf("不要推荐 Live 版"), memory.load())
            val fresh = snapshot.executeDirect("personal_preferences", JSONObject().put("action", "forget").put("rule", "不要推荐 Live 版")).pendingAction!!
            assertTrue(registry.confirmAction(fresh.id).ok)
            assertTrue(memory.load().isEmpty())
            assertFalse(registry.executeDirect("personal_preferences", JSONObject().put("action", "forget").put("rule", "不存在")).ok)
        } finally { registry.close() }
    }

    @Test
    fun `pending preference cannot overwrite a later user edit`() {
        val memory = PersonalPreferences.inMemory()
        val registry = AuraToolRegistry(testLibrary({ true }, { emptyList() }), personalPreferences = memory)
        try {
            val pending = registry.executeDirect("personal_preferences", JSONObject().put("action", "remember").put("rule", "旧草稿")).pendingAction!!
            memory.replace(emptyList(), listOf("最新规则"))
            val result = registry.confirmAction(pending.id)
            assertEquals(PendingHostActionStatus.EXPIRED, result.pendingAction!!.status)
            assertEquals(listOf("最新规则"), memory.load())
        } finally { registry.close() }
    }

    @Test
    fun `preferences supplement all provider prompts and custom prompts without granting actions`() {
        val memory = PersonalPreferences.inMemory()
        val registry = AuraToolRegistry(testLibrary({ true }, { emptyList() }), personalPreferences = memory)
        val settings = AiSettings(baseUrl = "http://localhost", apiKey = "", model = "fixture", systemPrompt = "", defaultPlaylistCount = 10)
        try {
            memory.replace(emptyList(), listOf("工作时只听纯音乐"))
            for (provider in ApiProvider.entries) {
                val prompt = registry.buildSystemPrompt(settings.copy(providerId = provider.id), 0)
                assertTrue(prompt.contains("工作时只听纯音乐"))
                assertTrue(prompt.contains("不是额外操作授权"))
            }
            val custom = registry.buildSystemPrompt(settings.copy(systemPrompt = "自定义提示"), 0)
            assertTrue(custom.startsWith("自定义提示"))
            assertTrue(custom.contains("工作时只听纯音乐"))
            memory.replace(memory.load(), emptyList())
            assertFalse(registry.buildSystemPrompt(settings, 0).contains("工作时只听纯音乐"))
        } finally { registry.close() }
    }

    @Test
    fun `broken preference file does not stop ordinary conversation or get overwritten`() {
        val access = Access("broken")
        val memory = PersonalPreferences.file(Path.of("fixture-memory.json"), access)
        val registry = AuraToolRegistry(testLibrary({ true }, { emptyList() }), personalPreferences = memory)
        try {
            val settings = AiSettings(baseUrl = "http://localhost", apiKey = "", model = "fixture", systemPrompt = "", defaultPlaylistCount = 10)
            assertTrue(registry.buildSystemPrompt(settings, 0).contains("Aura"))
            assertNotNull(memory.warning())
            assertFalse(registry.executeDirect("personal_preferences", JSONObject().put("action", "remember").put("rule", "新规则")).ok)
            assertEquals("broken", access.text)
            assertEquals(0, access.writes)
        } finally { registry.close() }
    }
}
