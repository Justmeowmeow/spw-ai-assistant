package com.spw.ai.assistant

import java.nio.file.Files
import java.nio.file.Path

/** 隔离夹具并保留失败现场；删除由工作区维护流程显式处理。 */
internal object TestWorkspace {
    private val root = Path.of(System.getProperty("aura.test.workspace", ".tmp/test-data")).toAbsolutePath().normalize()

    fun directory(prefix: String): Path {
        Files.createDirectories(root)
        return Files.createTempDirectory(root, prefix)
    }

    fun retain(path: Path) {
        require(path.toAbsolutePath().normalize().startsWith(root))
    }
}
