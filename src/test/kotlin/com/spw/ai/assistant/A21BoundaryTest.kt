package com.spw.ai.assistant

import java.lang.classfile.ClassFile
import java.lang.classfile.instruction.FieldInstruction
import java.lang.classfile.instruction.InvokeDynamicInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.constant.DirectMethodHandleDesc
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class A21BoundaryTest {
    private val localPackage = "com/spw/ai/assistant/"
    private val sdk = "com/xuncorp/spw/workshop/api/WorkshopApi"
    private val bridges = setOf("SpwHostDataBridge", "SpwLibraryFolderBridge", "SpwPlaybackQueueBridge")
        .map { localPackage + it }

    @Test
    fun `preset flow has no UI host conversation or executor calls and controller delegates its rules`() {
        val flow = references("PresetSettingsFlow")
        val forbidden = flow.filter {
            it.owner.startsWith("androidx/compose/") || it.owner.startsWith(sdk) ||
                it.owner.startsWith(localPackage + "Spw") || it.owner == localPackage + "ConversationCoordinator" ||
                it.owner.startsWith("java/util/concurrent/Executors") || it.owner.endsWith("ExecutorService")
        }
        assertEquals(emptyList(), forbidden)
        assertTrue(flow.any { it.owner == localPackage + "ModelCatalog" && it.member == "fetchModels" })
        assertTrue(flow.any { it.owner == localPackage + "LocalDataStore" && it.member == "savePresets" })
        val controller = references("EmbeddedUiController")
        assertTrue(controller.any { it.owner == localPackage + "PresetSettingsFlow" && it.member == "effectiveSettings" })
        assertTrue(controller.none { it.owner == localPackage + "ModelCatalog" })
        assertTrue(controller.none { it.owner == localPackage + "LocalDataStore" &&
            it.member in setOf("savePresets", "withUpsertedPreset", "withDeletedPreset") })
    }

    @Test
    fun `session and account collaborators have no UI host conversation or executor calls`() {
        for (name in listOf("ChatSessionFlow", "ChatGptAccountFlow")) {
            val refs = references(name)
            val forbidden = refs.filter {
                it.owner.startsWith("androidx/compose/") || it.owner.startsWith(sdk) ||
                    it.owner.startsWith(localPackage + "Spw") || it.owner == localPackage + "ConversationCoordinator" ||
                    it.owner.startsWith("java/util/concurrent/Executors") || it.owner.endsWith("ExecutorService")
            }
            assertEquals(emptyList(), forbidden, name)
        }
        val controller = references("EmbeddedUiController")
        assertTrue(controller.any { it.owner == localPackage + "ChatSessionFlow" && it.member == "rename" })
        assertTrue(controller.any { it.owner == localPackage + "ChatSessionFlow" && it.member.startsWith("upsertActive") })
        assertTrue(controller.any { it.owner == localPackage + "ChatGptAccountFlow" && it.member == "fetchSubscriptionModels" })
        assertTrue(controller.any { it.owner == localPackage + "ChatGptAccountFlow" && it.member == "signOut" })
    }

    @Test
    fun `library service and path rules do not call host adapters`() {
        for (name in listOf("LibraryService", "PathRules")) {
            val forbidden = references(name).filter {
                it.owner.startsWith(sdk) || it.owner.startsWith(localPackage + "Spw")
            }
            assertEquals(emptyList(), forbidden, name)
        }
    }

    @Test
    fun `path consumers no longer call concrete database playback or folder bridges`() {
        for (name in listOf("AuraToolRegistry", "AuraToolPreparation", "AuraFolderTools",
            "AuraLibraryMaintenance", "TrackFileAccessKt", "HostBehaviorSnapshot")) {
            val forbidden = references(name).filter { ref ->
                ref.owner.startsWith(sdk) || bridges.any { ref.owner == it || ref.owner.startsWith(it + "\$") }
            }
            assertEquals(emptyList(), forbidden, name)
        }
    }

    @Test
    fun `entry adapter retains all eight host read capabilities`() {
        val refs = references("SpwLibraryReadAdapterKt").map { it.owner + "." + it.member }.toSet()
        val expected = setOf(
            sdk + "\$Manager.isPermissionGranted", sdk + "\$Library.getAllTracks",
            sdk + "\$Playback.getCurrentMediaItem", sdk + "\$Playback.isPlaying",
            sdk + "\$Playback.getLyricsLines", localPackage + "SpwPlaybackQueueBridge.readCurrentQueue",
            localPackage + "SpwPlaybackQueueBridge.readLyricsPosition",
            localPackage + "SpwHostDataBridge.readListeningBehavior"
        )
        assertTrue(refs.containsAll(expected), "Missing adapter reads: ${expected - refs}")
        assertTrue(references("AiAssistantPlugin").any {
            it.owner == localPackage + "SpwLibraryReadAdapterKt" && it.member == "createSpwLibraryService"
        })
    }

    @Test
    fun `boundary scanner finds direct and deferred bridge calls without executing them`() {
        val refs = references("A21LeakingFixture", A21LeakingFixture::class.java)
        assertTrue(refs.any { it.owner == localPackage + "SpwHostDataBridge" && it.member == "readListeningBehavior" })
        assertTrue(refs.any { it.owner == localPackage + "SpwPlaybackQueueBridge" && it.member == "readCurrentQueue" })
        assertTrue(refs.any { it.owner == sdk + "\$Playback" && it.member == "isPlaying" })
    }

    private data class Reference(val caller: String, val method: String, val owner: String, val member: String)

    /** 包含编译器生成的嵌套类与 lambda 目标，不按源码里的类名关键词判断依赖。 */
    private fun references(simpleName: String, anchor: Class<*> = LibraryService::class.java): List<Reference> {
        val packagePath = Path.of(anchor.protectionDomain.codeSource.location.toURI()).resolve(localPackage)
        val paths = Files.list(packagePath).use { files ->
            files.filter {
                val name = it.fileName.toString()
                name == "$simpleName.class" || (name.startsWith(simpleName + "\$") && name.endsWith(".class"))
            }.toList()
        }
        assertTrue(paths.isNotEmpty(), "No compiled classes for $simpleName")
        return buildList {
            for (path in paths) {
                val model = ClassFile.of().parse(path)
                for (method in model.methods()) {
                    val code = method.code().orElse(null) ?: continue
                    for (instruction in code) {
                        fun addReference(owner: String, member: String) {
                            add(Reference(model.thisClass().asInternalName(), method.methodName().stringValue(), owner, member))
                        }
                        when (instruction) {
                            is InvokeInstruction -> addReference(instruction.owner().asInternalName(), instruction.name().stringValue())
                            is FieldInstruction -> addReference(instruction.owner().asInternalName(), instruction.name().stringValue())
                            is InvokeDynamicInstruction -> instruction.bootstrapArgs().filterIsInstance<DirectMethodHandleDesc>().forEach {
                                addReference(it.owner().descriptorString().removePrefix("L").removeSuffix(";"), it.methodName())
                            }
                            else -> Unit
                        }
                    }
                }
            }
        }
    }
}

private class A21LeakingFixture {
    fun direct() = SpwHostDataBridge.readListeningBehavior()
    fun deferred(): () -> HostQueueSnapshot? = { SpwPlaybackQueueBridge.readCurrentQueue() }
    fun sdk(): () -> Boolean = { com.xuncorp.spw.workshop.api.WorkshopApi.playback.isPlaying() }
}
