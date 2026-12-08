import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
}

android {
  namespace = "com.anuj.obsidian"
  compileSdk = 35
  ndkVersion = "28.2.13676358"

  val isReleaseBuild = gradle.startParameter.taskNames.any {
    it.contains("Release", ignoreCase = true) || it.contains("Bundle", ignoreCase = true)
  }

  defaultConfig {
    applicationId = "com.anuj.auvelis"
    minSdk = 24
    targetSdk = 35
    versionCode = 8
    versionName = "2.7.3"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

    ndk {
      if (isReleaseBuild) {
        abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        debugSymbolLevel = "SYMBOL_TABLE"
      } else {
        abiFilters += listOf("arm64-v8a", "x86_64")
      }
    }

    externalNativeBuild {
      cmake {
        cppFlags += "-std=c++17"
        arguments += listOf(
          "-DANDROID_STL=c++_shared",
          "-DBUILD_TESTING=OFF",
          "-DENABLE_SDL_UI=OFF",
          "-DENABLE_INSTALL=OFF",
          "-DENABLE_PLAYLIST=OFF",
          "-DBUILD_SHARED_LIBS=OFF"
        )
      }
    }
  }

  val isBundleBuild = gradle.startParameter.taskNames.any {
    it.contains("Bundle", ignoreCase = true)
  }
  val isReleaseApkBuild = isReleaseBuild && !isBundleBuild

  splits {
    abi {
      isEnable = isReleaseApkBuild
      reset()
      include("arm64-v8a", "armeabi-v7a", "x86_64")
      isUniversalApk = true
    }
  }

  androidResources {
    localeFilters += listOf("en")
  }

  bundle {
    abi {
      enableSplit = true
    }
    density {
      enableSplit = true
    }
    language {
      enableSplit = true
    }
  }

  packaging {
    jniLibs {
      useLegacyPackaging = false
    }
    resources {
      excludes += setOf(
        "/META-INF/{AL2.0,LGPL2.1}",
        "/META-INF/LICENSE*",
        "/META-INF/NOTICE*",
        "/META-INF/DEPENDENCIES",
        "/META-INF/maven/**",
        "/META-INF/proguard/**",
        "/META-INF/*.version",
        "/META-INF/INDEX.LIST",
        "/META-INF/com.android.tools/**",
        "DebugProbesKt.bin",
        "kotlin-tooling-metadata.json"
      )
    }
  }

  val isUnitTestOnly = gradle.startParameter.taskNames.isNotEmpty() &&
    gradle.startParameter.taskNames.all { it.contains("UnitTest", ignoreCase = true) }

  if (!isUnitTestOnly) {
    externalNativeBuild {
      cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
      }
    }
  }

  val releaseKeystoreProps = Properties().apply {
    val propsFile = file("${rootDir}/keystore.properties")
    if (propsFile.isFile) {
      propsFile.inputStream().use { load(it) }
    }
  }
  val releaseStoreFilePath = System.getenv("OBSIDIAN_RELEASE_STORE_FILE")?.takeIf { it.isNotBlank() }
    ?: releaseKeystoreProps.getProperty("storeFile")?.takeIf { it.isNotBlank() }
  val releaseStoreFile = releaseStoreFilePath?.let { file(it) }?.takeIf { it.isFile }
  val releaseStorePassword = System.getenv("OBSIDIAN_RELEASE_STORE_PASSWORD")?.takeIf { it.isNotBlank() }
    ?: releaseKeystoreProps.getProperty("storePassword")?.takeIf { it.isNotBlank() }
  val releaseKeyAlias = System.getenv("OBSIDIAN_RELEASE_KEY_ALIAS")?.takeIf { it.isNotBlank() }
    ?: releaseKeystoreProps.getProperty("keyAlias")?.takeIf { it.isNotBlank() }
  val releaseKeyPassword = System.getenv("OBSIDIAN_RELEASE_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
    ?: releaseKeystoreProps.getProperty("keyPassword")?.takeIf { it.isNotBlank() }
  val hasReleaseSigning = releaseStoreFile != null &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

  signingConfigs {
    getByName("debug") {
      if (file("${rootDir}/debug.keystore").exists()) {
        storeFile = file("${rootDir}/debug.keystore")
      }
    }
    create("release") {
      if (hasReleaseSigning) {
        storeFile = releaseStoreFile
        storePassword = releaseStorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      if (hasReleaseSigning) {
        signingConfig = signingConfigs.getByName("release")
      }
    }
    debug {
      signingConfig = signingConfigs.getByName("debug")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures {
    compose = true
    buildConfig = true
  }

  lint {
    checkReleaseBuilds = false
  }

  testOptions { unitTests { isIncludeAndroidResources = true } }
}

kotlin {
  compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
  }
}

composeCompiler {
  stabilityConfigurationFiles.add(project.layout.projectDirectory.file("compose_compiler_config.conf"))
  if (project.findProperty("obsidian.composeReports") == "true") {
    reportsDestination = layout.buildDirectory.dir("compose_compiler")
    metricsDestination = layout.buildDirectory.dir("compose_compiler")
  }
}

ksp {
  arg("room.schemaLocation", "$projectDir/schemas")
}

secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

dependencies {
  implementation("sh.calvin.reorderable:reorderable:3.1.0")
  implementation("androidx.documentfile:documentfile:1.0.1")
  implementation("androidx.work:work-runtime-ktx:2.9.1")
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.exoplayer.hls)
  implementation(libs.androidx.media3.exoplayer.dash)
  implementation(libs.androidx.media3.common)
  implementation(libs.androidx.media3.session)
  implementation(platform(libs.androidx.compose.bom))
  
  implementation(libs.androidx.activity.compose)
  
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation("androidx.compose.animation:animation")
  implementation(libs.androidx.compose.ui.tooling.preview)
  
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.metrics.performance)
  implementation(libs.androidx.profileinstaller)
  implementation("androidx.palette:palette-ktx:1.0.0")
  // Unused dependency commented out to reduce APK size:
  // implementation("androidx.constraintlayout:constraintlayout-compose:1.1.1")
  
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  
  implementation(libs.okhttp)
  implementation("net.jthink:jaudiotagger:3.0.1")
  
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)

  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)

  "ksp"(libs.androidx.room.compiler)
}
