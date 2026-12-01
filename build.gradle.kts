import com.xuncorp.spw.workshop.gradle.PluginPermission
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.internal.KaptGenerateStubsTask

plugins {
    id("java-library")
    id("org.jetbrains.kotlin.kapt")
    alias(libs.plugins.jetbrains.kotlin.jvm)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.spw.workshop)
}

group = "com.spw.ai.assistant"
version = "1.2.0-beta.1"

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

tasks.withType<KaptGenerateStubsTask>().configureEach {
    compilerOptions.freeCompilerArgs.set(listOf("-jvm-default=no-compatibility"))
}

dependencies {
    compileOnly(kotlin("stdlib"))

    compileOnly(libs.spw.workshop.api)
    kapt(libs.spw.workshop.api)

    // 复用 SPW 宿主的 Compose 运行时，不打进插件 lib/
    compileOnly(libs.compose.runtime)
    compileOnly(libs.compose.foundation)
    compileOnly(libs.compose.ui)

    implementation(libs.org.json)

    testImplementation(kotlin("test"))
    testImplementation(libs.spw.workshop.api)
    testImplementation(libs.compose.runtime)
    testImplementation(libs.compose.foundation)
    testImplementation(libs.compose.ui)
}

tasks.test {
    useJUnitPlatform()
}

spmod {
    PluginClass = "com.spw.ai.assistant.AiAssistantPlugin"
    PluginId = "com.spw.ai.assistant"
    PluginName = "AI 音乐助手"
    PluginDescription = "支持自定义 OpenAI 兼容 API 与多组预设切换，内嵌 SPW 左侧栏原生界面，流式对话结合本地曲库智能选歌并一键载入播放队列开播"
    PluginVersion = "1.2.0-beta.1"
    PluginProvider = "AI Music Assistant"
    PluginHasConfig = true
    PluginOpenSourceUrl = "https://github.com/Justmeowmeow/spw-ai-assistant"
    PluginPermissions = listOf(
        PluginPermission.KEY_BINDINGS,
        PluginPermission.LIBRARY_READ,
        PluginPermission.CLASS_TRANSFORM
    )
}
