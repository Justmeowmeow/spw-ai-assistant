package com.spw.ai.assistant

import java.awt.Desktop
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

/** 随插件分发的 HTML 是手册唯一正文；只导出静态资源，不读取用户配置或启动服务。 */
internal object EmbeddedUserManual {
    fun open(
        directory: Path = LocalDataStore.defaultDataDir().resolve("manual"),
        browse: (URI) -> Unit = { Desktop.getDesktop().browse(it) }
    ): Path {
        val html = checkNotNull(javaClass.getResourceAsStream("/manual.html")) { "插件未包含用户手册。" }
            .use { it.readBytes() }
        Files.createDirectories(directory)
        val target = directory.resolve("index.html")
        Files.write(target, html)
        browse(target.toUri())
        return target
    }
}