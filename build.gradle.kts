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

val pluginVersion = "1.4.3"

group = "com.spw.ai.assistant"
version = pluginVersion

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

val buildInfoDir = layout.buildDirectory.dir("generated/source/buildInfo/kotlin")

val generateBuildInfo = tasks.register("generateBuildInfo") {
    inputs.property("pluginVersion", pluginVersion)
    outputs.dir(buildInfoDir)
    doLast {
        val outFile = buildInfoDir.get().file("com/spw/ai/assistant/BuildInfo.kt").asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(
            """
            package com.spw.ai.assistant

            internal object BuildInfo {
                const val VERSION: String = "$pluginVersion"
                const val USER_AGENT: String = "Aura-SPW/$pluginVersion"
            }
            """.trimIndent() + "\n",
            Charsets.UTF_8
        )
    }
}

sourceSets {
    main {
        kotlin.srcDir(generateBuildInfo)
    }
}

tasks.processResources {
    from(projectDir) {
        include("LICENSE", "THIRD_PARTY_NOTICES.md")
        into("META-INF")
    }
    inputs.property("pluginVersion", pluginVersion)
    filesMatching("preference_config.json") {
        filter { line -> line.replace("__PLUGIN_VERSION__", pluginVersion) }
    }
    from("cli") {
        include("aura.py", "aura.cmd", "RUNTIME-NOTICES.html")
        into("cli")
    }
    val nativeCli = layout.projectDirectory.file("cli/target/release/aura.exe")
    from(nativeCli) { into("cli") }
    doFirst {
        if (providers.gradleProperty("requireNativeCli").orNull == "true") {
            check(nativeCli.asFile.isFile) { "发布前先 cargo build --release --locked --manifest-path cli/Cargo.toml" }
        }
    }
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

    // 复用 SPW 宿主的 Compose 与 SaltUI 运行时，不打进插件 lib/
    compileOnly(libs.compose.runtime)
    compileOnly(libs.compose.foundation)
    compileOnly(libs.compose.ui)
    compileOnly(libs.salt.ui)

    implementation(libs.org.json)

    testImplementation(kotlin("test"))
    testImplementation(libs.spw.workshop.api)
    testImplementation(libs.compose.runtime)
    testImplementation(libs.compose.foundation)
    testImplementation(libs.compose.ui)
    testImplementation(libs.salt.ui)
}

val testHostSymbolVerifier = tasks.register<JavaExec>("testHostSymbolVerifier") {
    group = "verification"
    description = "Run offline reflection/Hook contract verifier fixtures with JDK 25"
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(25))
    })
    mainClass.set("scripts/VerifyHostSymbolsTest.java")
    workingDir(layout.projectDirectory)
    args(layout.projectDirectory.dir(".tmp/test-data").asFile.absolutePath)
}

tasks.test {
    dependsOn(testHostSymbolVerifier)
    useJUnitPlatform()
    systemProperty("aura.test.workspace", layout.projectDirectory.dir(".tmp/test-data").asFile.absolutePath)
}

spmod {
    PluginClass = "com.spw.ai.assistant.AiAssistantPlugin"
    PluginId = "com.spw.ai.assistant"
    PluginName = "Aura"
    PluginDescription = "AI 音乐助手，支持外接 API Key，结合本地曲库对话分析品味、智能选歌并一键起播"
    PluginVersion = pluginVersion
    PluginProvider = "Justmeowmeow"
    PluginHasConfig = true
    PluginOpenSourceUrl = "https://github.com/Justmeowmeow/spw-ai-assistant"
    PluginPermissions = listOf(
        PluginPermission.LIBRARY_READ,
        PluginPermission.CLASS_TRANSFORM
    )
}
