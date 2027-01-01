pluginManagement {
    repositories {
        google()
        // Google's official Maven Central mirror avoids HTTP 429 rate limits on shared GitHub Actions runners.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    // Provisions the JDK 21 the test JVMs need (InnerTubeX ships Java 21 bytecode).
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's official Maven Central mirror avoids HTTP 429 rate limits on shared GitHub Actions runners.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        // JitPack builds anyone's GitHub repo on demand, so it serves InnerTubeX and nothing else,
        // and InnerTubeX comes from nowhere else. Its files are pinned in gradle/verification-metadata.xml.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter {
                includeGroup("com.github.MetrolistGroup.innertubex")
                includeGroup("com.github.teamnewpipe")
                includeGroup("com.github.TeamNewPipe")
            }
        }
    }
}

rootProject.name = "Oriel"
include(":core")
include(":app")
