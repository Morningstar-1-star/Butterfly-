plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api("com.github.MetrolistGroup.innertubex:innertubex:v0.10.0")
    api("io.ktor:ktor-client-okhttp:3.6.2")
    api("io.ktor:ktor-client-content-negotiation:3.6.2")
    api("io.ktor:ktor-serialization-kotlinx-json:3.6.2")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    api("com.squareup.okhttp3:okhttp:5.5.0")

    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // Compiles to 17 for Android, but InnerTubeX is Java 21 bytecode, so the test JVM must be 21.
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    // Live tests hit YouTube; opt in with -Plive=true so offline builds stay green.
    systemProperty("oriel.live", project.findProperty("live")?.toString() ?: "false")
    project.findProperty("ids")?.let { systemProperty("oriel.ids", it.toString()) }
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
