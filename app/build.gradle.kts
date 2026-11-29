plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.google.services)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  val enableAbiSplits = project.findProperty("enableAbiSplits")?.toString()?.toBoolean() == true

  defaultConfig {
    applicationId = "com.aistudio.butterfly.youtubeclient"
    minSdk = 28
    targetSdk = 36
    versionCode = 6
    versionName = "0.0.6-alpha"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    if (!enableAbiSplits) {
      ndk {
        abiFilters += listOf("arm64-v8a")
      }
    }

    val poTokenUrl: String = (project.findProperty("PO_TOKEN_SERVER_URL") as String?) ?: "http://127.0.0.1:4416"
    buildConfigField("String", "PO_TOKEN_SERVER_URL", "\"$poTokenUrl\"")
  }

  androidResources {
    localeFilters += listOf("en", "hi", "ru")
  }

  packaging {
    dex {
      useLegacyPackaging = true
    }
    jniLibs {
      useLegacyPackaging = true
    }
    resources {
      excludes += listOf(
        "/META-INF/{AL2.0,LGPL2.1}",
        "/META-INF/DEPENDENCIES",
        "/META-INF/LICENSE*",
        "/META-INF/NOTICE*",
        "/META-INF/README*",
        "/META-INF/CHANGES*",
        "/META-INF/*.txt",
        "/META-INF/proguard/*",
        "/META-INF/**/module-info.class",
        "META-INF/*.kotlin_module",
        "META-INF/*.version",
        "/META-INF/services/javax.script.ScriptEngineFactory",
        "META-INF/services/javax.script.ScriptEngineFactory",
        "DebugProbesKt.bin"
      )
    }
  }

  splits {
    abi {
      isEnable = enableAbiSplits
      reset()
      include("arm64-v8a")
      isUniversalApk = false
    }
  }

  signingConfigs {
    create("release") {
      val keystorePath =
        System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      val kFile = file(keystorePath)
      if (kFile.exists()) {
        storeFile = kFile
        storePassword = System.getenv("STORE_PASSWORD") ?: "android"
        keyAlias = System.getenv("KEY_ALIAS") ?: "upload"
        keyPassword = System.getenv("KEY_PASSWORD") ?: "android"
      }
    }
  }

  buildTypes {
    release {
      isCrunchPngs = true
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro"
      )
      val releaseKeystore = file(System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks")
      signingConfig = if (releaseKeystore.exists()) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
    }

    debug {
      // Uses Android Gradle Plugin's automatic default debug keystore.
    }
  }

  compileOptions {
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures {
    compose = true
    buildConfig = true
  }

  testOptions {
    unitTests {
      isIncludeAndroidResources = true
    }
  }

  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
}

configurations.configureEach {
  resolutionStrategy {
    // Align protobuf-javalite with firebase-firestore / protolite-well-known-types:18.0.1
    // (NewPipeExtractor only uses standard protobuf-javalite 3.x lite runtime classes)
    force("com.google.protobuf:protobuf-javalite:3.25.5")
  }
}

dependencies {
  coreLibraryDesugaring(libs.desugar.jdk.libs)

  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.core.splashscreen)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.coil.compose)

  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.exoplayer.hls)
  implementation(libs.androidx.media3.exoplayer.dash)
  implementation(libs.androidx.media3.ui)
  implementation(libs.androidx.media3.common)
  // implementation(libs.androidx.media3.effect)
  implementation(libs.androidx.media3.datasource)
  implementation(libs.androidx.media3.database)
  implementation(libs.androidx.media3.datasource.okhttp)
  // implementation(libs.play.services.mlkit.text.recognition)

  implementation(libs.newpipe.extractor)
  implementation(libs.jsoup)

  implementation(libs.yt.dlp.android)
  // implementation(libs.yt.dlp.android.compat)

  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(platform(libs.firebase.bom))
  implementation(libs.firebase.firestore)
  implementation(libs.firebase.auth)
  implementation(libs.firebase.ai)
  implementation(libs.firebase.appcheck.recaptcha)
  implementation(libs.firebase.appcheck.debug)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  implementation(libs.okhttp)
  implementation(libs.okhttp.dnsoverhttps)

  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.roborazzi)
  testImplementation(libs.roborazzi.compose)
  testImplementation(libs.roborazzi.junit.rule)

  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)

  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)

  "ksp"(libs.androidx.room.compiler)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.work.runtime.ktx)
}
