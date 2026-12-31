import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("io.github.takahirom.roborazzi")
}

val hostQuickJsNative: Configuration by configurations.creating { isTransitive = false }
val hostQuickJsDir = layout.buildDirectory.dir("hostJni")
val hostQuickJs = tasks.register<Sync>("hostQuickJs") {
    from({ hostQuickJsNative.map { zipTree(it) } }) { include("jni/linux_x64/*"); eachFile { path = name } }
    into(hostQuickJsDir)
    includeEmptyDirs = false
}

// CodeQL's own set-up runs a plain `assemble`; the debug variant is all the code it has to see, without R8.
if (System.getenv("CODEQL_ACTION_VERSION") != null) {
    androidComponents { beforeVariants { it.enable = it.buildType == "debug" } }
}

android {
    namespace = "app.oriel"
    // Compose is compiled against 37.1; runtime behaviour targets 36.
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "com.butterfly.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 271
        versionName = "1.1.27-beta"
        // Opt-in usage counts (see Telemetry.kt). Empty, the default, builds an app that reports
        // nowhere and never asks: set -PaptabaseKey=A-EU-… or APTABASE_KEY for official releases.
        val aptabaseKey = (project.findProperty("aptabaseKey") as String?) ?: System.getenv("APTABASE_KEY") ?: ""
        buildConfigField("String", "APTABASE_KEY", "\"$aptabaseKey\"")
    }

    signingConfigs {
        // Release builds need keystore.properties (see keystore.properties.example); debug builds,
        // tests and lint don't. The release workflow points ORIEL_SIGNING_PROPERTIES at a file
        // outside the checkout, so no secret is ever in it.
        val env = System.getenv("ORIEL_SIGNING_PROPERTIES")
        val props = env?.let(::File) ?: rootProject.file("keystore.properties")
        if (env != null && !props.exists()) throw GradleException("ORIEL_SIGNING_PROPERTIES points at $env, which doesn't exist")
        if (props.exists()) {
            val p = Properties().apply { props.inputStream().use { load(it) } }
            create("release") {
                storeFile = rootProject.file(p.getProperty("storeFile"))
                storePassword = p.getProperty("storePassword")
                keyAlias = p.getProperty("keyAlias")
                keyPassword = p.getProperty("keyPassword")
            }
        } else {
            val ciKeystore = System.getenv("KEYSTORE_PATH")?.let(::File) ?: rootProject.file("my-upload-key.jks")
            if (ciKeystore.exists()) {
                create("release") {
                    storeFile = ciKeystore
                    storePassword = System.getenv("STORE_PASSWORD") ?: "android"
                    keyAlias = System.getenv("KEY_ALIAS") ?: "upload"
                    keyPassword = System.getenv("KEY_PASSWORD") ?: "android"
                }
            }
        }
    }

    splits {
        // One APK per architecture, smaller to download, plus a universal one that runs anywhere.
        // They share a versionCode: each is a complete app, and installing any over another updates it.
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = false
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            // R8 is on for speed, not size: Compose runs measurably slower un-optimized.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Sign with release keystore if present; otherwise debug key so CI builds remain installable.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        // The release's code (R8, not debuggable) under the debug package and key: the one to judge
        // smoothness on. A debug build runs Compose unoptimised.
        create("dev") {
            initWith(getByName("release"))
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/*.kotlin_module",
                "META-INF/versions/9/previous-compilation-data.bin",
                "META-INF/{AL2.0,LGPL2.1}",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/README*",
                "META-INF/CHANGES*",
                "META-INF/*.txt",
                "META-INF/proguard/*",
                "META-INF/**/module-info.class",
                "META-INF/services/javax.script.ScriptEngineFactory",
                "DebugProbesKt.bin",
            )
            pickFirsts += setOf("META-INF/LICENSE.md", "META-INF/LICENSE.txt", "META-INF/NOTICE.md")
        }
    }

    lint {
        // Findings that predate CI are frozen here; anything new fails the build. Don't add to it.
        baseline = file("lint-baseline.xml")
        abortOnError = true
        warningsAsErrors = true
        // Dependabot handles version updates; a new upstream release must not break validation.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                val capture = listOf("record", "compare", "verify").any { mode ->
                    project.findProperty("roborazzi.test.$mode") == "true" ||
                        gradle.startParameter.taskNames.any { name -> name.substringAfterLast(':').startsWith("${mode}Roborazzi") }
                }
                if (!capture) {
                    it.useJUnit { excludeCategories("app.oriel.ui.ScreenshotOnly") }
                }
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                it.systemProperty("oriel.live", project.findProperty("live")?.toString() ?: "false")
                project.findProperty("link")?.let { link -> it.systemProperty("oriel.link", link.toString()) }
                // Which videos the live playback tests play; also an input, so a new list reruns them.
                project.findProperty("ids")?.let { ids -> it.systemProperty("oriel.ids", ids.toString()) }
                if (project.findProperty("frames") != "true") {
                    it.exclude("**/FrameCostTest.class")
                }
                it.systemProperty("oriel.record", project.findProperty("record")?.toString() ?: "false")
                it.systemProperty("oriel.lab", project.findProperty("lab")?.toString() ?: "false")
                project.findProperty("labOnly")?.let { only -> it.systemProperty("oriel.labOnly", only.toString()) }
                it.inputs.dir("src/test/screenshots").withPathSensitivity(PathSensitivity.RELATIVE)
                it.maxHeapSize = "2g"
                // QuickJS (cipher solving) is Android-native in the app; its desktop build has the
                // same JNI exports, so the host tests load that one and play the fixed-quality streams too.
                it.dependsOn(hostQuickJs)
                it.systemProperty("java.library.path", hostQuickJsDir.get().asFile.absolutePath)
                // InnerTubeX is Java 21 bytecode; D8 handles it for the APK, but Robolectric loads it on the host JVM.
                it.javaLauncher.set(project.extensions.getByType<JavaToolchainService>().launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
            }
        }
    }
}

// Without a release key the release APKs come out unsigned, never debug-signed: Android won't
// install them, so they can't pass for a release. Code scanning builds `assemble` this way. The
// release workflow refuses to publish anything not signed with the release certificate.
val hasReleaseSigning = android.signingConfigs.findByName("release") != null
tasks.matching { it.name == "packageRelease" || it.name == "signReleaseBundle" }.configureEach {
    doFirst {
        if (!hasReleaseSigning) {
            logger.warn("No release signing key: these release APKs are unsigned and won't install. Copy keystore.properties.example to keystore.properties to sign them (docs/RELEASING.md).")
        }
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("app/compose-stability.conf"))
}

dependencies {
    implementation(project(":core"))

    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.core:core-splashscreen:1.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-process:2.11.0")
    implementation("androidx.navigation:navigation-compose:2.10.2")

    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-datasource:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    implementation("androidx.media3:media3-database:1.11.1")
    implementation("androidx.media3:media3-ui-compose:1.11.1")

    // Slim native Butterfly engines (NewPipeExtractor, Jsoup, DoH, WorkManager)
    // Removed heavy native bloat: yt-dlp-android (~18.3 MB comp, outdated 2024-12-13),
    // sherpa-onnx (~9.8 MB comp), and mlkit:translate (~6.5 MB comp).
    // yt-dlp now runs latest version on Butterfly-MediaServer.
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.26.4")
    implementation("org.jsoup:jsoup:1.19.1")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:5.5.0")
    implementation("androidx.work:work-runtime-ktx:2.11.1")

    implementation("io.coil-kt.coil3:coil-compose:3.6.3")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.6.3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    hostQuickJsNative("io.github.dokar3:quickjs-kt-jvm:1.0.15")
    testImplementation("junit:junit:4.13.2")
    // Fake MediaCodec decoders, so ExoPlayer can play a live stream under Robolectric.
    testImplementation("androidx.media3:media3-test-utils-robolectric:1.11.1")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.81.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.81.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("androidx.test:core-ktx:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
