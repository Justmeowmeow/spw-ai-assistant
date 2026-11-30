import com.xuncorp.spw.workshop.gradle.PluginPermission
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("java-library")
    id("org.jetbrains.kotlin.kapt")
    alias(libs.plugins.jetbrains.kotlin.jvm)
    alias(libs.plugins.spw.workshop)
}

group = "com.spw.ai.assistant"
version = "1.1.0"

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

kotlin {
    jvmToolchain(25)

    compilerOptions {
        jvmTarget = JvmTarget.JVM_25
        freeCompilerArgs.add("-jvm-default=no-compatibility")
    }
}

dependencies {
    compileOnly(kotlin("stdlib"))

    compileOnly(libs.spw.workshop.api)
    kapt(libs.spw.workshop.api)

    implementation(libs.org.json)

    testImplementation(kotlin("test"))
    testImplementation(libs.spw.workshop.api)
}

tasks.test {
    useJUnitPlatform()
}

spmod {
    PluginClass = "com.spw.ai.assistant.AiAssistantPlugin"
    PluginId = "com.spw.ai.assistant"
    PluginName = "AI 音乐助手"
    PluginDescription = "支持自定义 OpenAI 兼容 API 与多组预设切换，流式对话结合本地曲库进行音乐品味问答与智能选歌，并一键导出 M3U8 歌单"
    PluginVersion = "1.1.0"
    PluginProvider = "AI Music Assistant"
    PluginHasConfig = true
    PluginPermissions = listOf(
        PluginPermission.KEY_BINDINGS,
        PluginPermission.LIBRARY_READ
    )
}
