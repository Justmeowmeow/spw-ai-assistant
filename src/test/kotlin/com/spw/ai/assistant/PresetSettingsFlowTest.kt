package com.spw.ai.assistant

import java.io.IOException
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PresetSettingsFlowTest {
    private val catalog = object : ModelCatalog {
        override fun fetchModels(settings: AiSettings) = listOf(settings.model)
        override fun testConnection(settings: AiSettings) = "已连接 ${settings.model}"
    }

    @Test
    fun `preset edits use their supplied state and leave disk writing to the caller`() {
        var writes = 0
        val access = object : JsonFileAccess {
            override fun read(path: Path): String? = null
            override fun writeAtomic(path: Path, content: String) { writes++ }
        }
        val flow = PresetSettingsFlow(LocalDataStore(TestWorkspace.directory("preset-edits-"), access), catalog)
        val a = preset("a")
        val initial = PresetsState("a", listOf(a))
        assertSame(initial, flow.delete(initial, "a").state)
        assertEquals(StatusTone.WARN, flow.delete(initial, "a").feedback?.tone)
        assertSame(initial, flow.select(initial, "missing").state)
        assertSame(initial, flow.select(initial, "a").state)
        val saved = flow.save(initial, preset("b")).state
        assertEquals(listOf("a", "b"), saved.presets.map { it.id })
        assertEquals("b", saved.activePresetId)
        val effort = ReasoningEffort.entries.first { it != ReasoningEffort.DEFAULT }
        val changed = flow.setReasoningEffort(saved, effort).state
        assertEquals(effort.id, changed.activePreset().reasoningEffort)
        assertEquals(a, changed.presets.first())
        assertSame(changed, flow.setReasoningEffort(changed, effort).state)
        val selected = flow.select(changed, "a").state
        val deleted = flow.delete(selected, "a").state
        assertEquals("b", deleted.activePresetId)
        assertEquals(effort.id, deleted.activePreset().reasoningEffort)
        assertSame(deleted, flow.delete(deleted, "missing").state)
        assertEquals(0, writes)
        assertTrue(flow.persist(deleted).isSuccess)
        assertEquals(1, writes)
        assertEquals("a", initial.activePresetId)
    }

    @Test
    fun `effective settings combine active preset with host preferences and subscription status`() {
        val flow = PresetSettingsFlow(LocalDataStore(TestWorkspace.directory("preset-effective-")), catalog)
        val named = preset("a").copy(providerId = ApiProvider.DEEPSEEK.id, baseUrl = "https://ignored.invalid", apiKey = "fixture")
        val prefs = HostPreferences(defaultPlaylistCount = 25, showSidebarEntry = false, autoSwitchToListLoop = false)
        val settings = flow.effectiveSettings(PresetsState("a", listOf(named)), prefs)
        assertEquals(ApiProvider.DEEPSEEK.defaultBaseUrl, settings.baseUrl)
        assertEquals(25, settings.defaultPlaylistCount)
        assertFalse(settings.showSidebarEntry)
        assertFalse(settings.autoSwitchToListLoop)
        assertEquals(named.systemPrompt, settings.systemPrompt)
        assertTrue(flow.isConfigured(named, false))
        assertFalse(flow.isConfigured(named.copy(apiKey = ""), false))
        assertTrue(flow.isConfigured(named.copy(baseUrl = "http://localhost:11434", apiKey = ""), false))
        val custom = named.copy(providerId = ApiProvider.CUSTOM.id, baseUrl = "https://custom.invalid/v1")
        assertEquals(custom.baseUrl, flow.effectiveSettings(PresetsState("a", listOf(custom)), prefs).baseUrl)
        val subscription = named.copy(providerId = ApiProvider.CHATGPT_SUBSCRIPTION.id)
        assertFalse(flow.isConfigured(subscription, false))
        assertTrue(flow.isConfigured(subscription, true))
    }

    @Test
    fun `model results distinguish a successful empty list from failure and preserve interrupts`() {
        val settings = AiSettings(ApiProvider.OLLAMA.id, ApiProvider.OLLAMA.defaultBaseUrl, "", "fixture", "", 15)
        var failure: Throwable? = null
        val fake = object : ModelCatalog {
            override fun fetchModels(settings: AiSettings): List<String> {
                failure?.let { throw it }
                return emptyList()
            }
            override fun testConnection(settings: AiSettings): String {
                failure?.let { throw it }
                return "连接成功"
            }
        }
        val flow = PresetSettingsFlow(LocalDataStore(TestWorkspace.directory("preset-model-results-")), fake)
        assertEquals(emptyList(), flow.fetchModels(settings).models)
        assertEquals(StatusTone.SUCCESS, flow.fetchModels(settings).feedback.tone)
        failure = IOException("fixture failure")
        assertEquals(null, flow.fetchModels(settings).models)
        assertEquals(StatusTone.ERROR, flow.fetchModels(settings).feedback.tone)
        assertEquals("fixture failure", flow.testConnection(settings).feedback.text)
        failure = InterruptedException("fixture interrupt")
        try {
            assertEquals(StatusTone.ERROR, flow.testConnection(settings).feedback.tone)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
        failure = AssertionError("fixture fatal error")
        assertFailsWith<AssertionError> { flow.fetchModels(settings) }
    }

    @Test
    fun `failed persistence retains the original document and the edited in memory state`() {
        val dir = TestWorkspace.directory("preset-persist-failure-")
        val store = LocalDataStore(dir)
        val original = PresetsState("a", listOf(preset("a")))
        store.savePresets(original)
        val access = object : JsonFileAccess {
            override fun read(path: Path) = NioJsonFileAccess.read(path)
            override fun writeAtomic(path: Path, content: String) { throw IOException("fixture write failure") }
        }
        val flow = PresetSettingsFlow(LocalDataStore(dir, access), catalog)
        val edited = flow.save(original, preset("b")).state
        assertTrue(flow.persist(edited).isFailure)
        assertEquals("b", edited.activePresetId)
        assertEquals(original, store.loadPresets { error("not missing") })
    }

    private fun preset(id: String) = ApiPreset(id, id, ApiProvider.OLLAMA.id, ApiProvider.OLLAMA.defaultBaseUrl, "", id, "prompt-$id")
}
