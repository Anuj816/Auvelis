import java.util.Properties
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.chaquopy)
}

// Single authoritative bundled Python package versions for reproducible builds.
// To intentionally upgrade bundled packages:
//   1. Verify the target yt-dlp and yt-dlp-ejs versions are compatible on PyPI (`py3-none-any.whl`).
//   2. Update these three constants together and run `:app:assembleDebug` + `:app:testDebugUnitTest`.
// BuildConfig.BUNDLED_YTDLP_VERSION and BuildConfig.BUNDLED_YTDLP_EJS_VERSION stay automatically synchronized.
val bundledYtDlpVersion = "2026.12.6"
val bundledYtDlpEjsVersion = "0.9.0"
val bundledCertifiVersion = "2026.11.20"

android {
  namespace = "com.anuj.obsidian"
  compileSdk = 35
  ndkVersion = "28.2.13676358"

  // Chaquopy strictly requires ndk.abiFilters in defaultConfig (or productFlavors) and ignores buildTypes[].ndk.abiFilters.
  // CI passes -PabiTarget=arm64 to publish a smaller per-CPU APK; every other build stays universal.
  // Keep debugSymbolLevel variant-scoped in buildTypes.release.ndk below.
  val taskNames = gradle.startParameter.taskNames
  val isDebugOnlyInvocation = taskNames.isNotEmpty() && taskNames.all { task ->
    (task.contains("Debug", ignoreCase = true) || task.contains("UnitTest", ignoreCase = true)) &&
      !task.contains("Release", ignoreCase = true) &&
      !task.contains("Bundle", ignoreCase = true)
  }
  val includeX86_64Release = project.findProperty("includeX86_64Release")?.toString()?.toBoolean() == true
  val abiTarget = project.findProperty("abiTarget")?.toString()?.trim()?.lowercase()

  defaultConfig {
    applicationId = "com.anuj.auvelis"
    minSdk = 24
    targetSdk = 35
    versionCode = 67
    versionName = "2.17.10"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    buildConfigField("String", "BUNDLED_YTDLP_VERSION", "\"$bundledYtDlpVersion\"")
    buildConfigField("String", "BUNDLED_YTDLP_EJS_VERSION", "\"$bundledYtDlpEjsVersion\"")

    ndk {
      abiFilters += when (abiTarget) {
        "arm64" -> listOf("arm64-v8a")
        "universal" -> listOf("arm64-v8a", "armeabi-v7a")
        else -> if (isDebugOnlyInvocation) {
          listOf("arm64-v8a", "x86_64")
        } else if (includeX86_64Release) {
          listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        } else {
          listOf("arm64-v8a", "armeabi-v7a")
        }
      }
    }

    externalNativeBuild {
      cmake {
        cppFlags += "-std=c++17"
        arguments += listOf(
          "-DANDROID_STL=c++_static",
          "-DBUILD_TESTING=OFF",
          "-DENABLE_SDL_UI=OFF",
          "-DENABLE_INSTALL=OFF",
          "-DENABLE_PLAYLIST=OFF",
          "-DBUILD_SHARED_LIBS=OFF"
        )
      }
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
      // Compress native .so libraries in the APK (~60% smaller APK download) while preserving
      // 16KB ELF PT_LOAD alignment (-Wl,-z,max-page-size=16384) and Play Store AAB ABI splits.
      useLegacyPackaging = true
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
        enableV1Signing = true
        enableV2Signing = true
        enableV3Signing = true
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
      ndk {
        debugSymbolLevel = "SYMBOL_TABLE"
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
    checkReleaseBuilds = true
  }

  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        // Robolectric + Compose tests routinely exceed the forked JVM's default heap;
        // an OOM there poisons AppOpsManager's class init and mass-fails unrelated tests.
        it.maxHeapSize = "2g"
        // Recycle the test JVM periodically: a single never-recycled fork accumulated
        // native/heap state and died with a Robolectric SQLite SIGSEGV (exit 134),
        // losing every result. 200 caps the blast radius; 1 fork at a time bounds heap.
        it.forkEvery = 200
        it.maxParallelForks = 1
        // Serve the android-all runtime jar from a Gradle-resolved local directory instead
        // of downloading it mid-test (a flaky Maven fetch used to fail whole CI runs).
        it.systemProperty("robolectric.offline", "true")
        it.systemProperty(
          "robolectric.dependency.dir",
          layout.buildDirectory.dir("robolectric-deps").get().asFile.absolutePath
        )
      }
    }
  }

  sourceSets {
    getByName("test") {
      java.srcDir(rootProject.file("buildSrc/src/main/java"))
    }
  }
}

kotlin {
  compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
  }
}

composeCompiler {
  if (project.findProperty("obsidian.composeReports") == "true") {
    reportsDestination = layout.buildDirectory.dir("compose_compiler")
    metricsDestination = layout.buildDirectory.dir("compose_compiler")
  }
}

ksp {
  arg("room.schemaLocation", "$projectDir/schemas")
}

val requiredChaquopyPythonVersion = "3.11"

val configuredChaquopyPython = (project.findProperty("chaquopyBuildPython") as? String)?.trim()?.takeIf { it.isNotEmpty() }
  ?: System.getenv("CHAQUOPY_BUILD_PYTHON")?.trim()?.takeIf { it.isNotEmpty() }
  ?: System.getenv("AUVELIS_PYTHON_311")?.trim()?.takeIf { it.isNotEmpty() }

val resolvedBuildPython = try {
  com.anuj.obsidian.build.PythonInterpreterDetector.resolveBuildPythonForCurrentHost(
    requiredChaquopyPythonVersion,
    configuredChaquopyPython
  )
} catch (e: IllegalStateException) {
  throw GradleException(e.message ?: "Unable to resolve Python $requiredChaquopyPythonVersion for Chaquopy", e)
}

chaquopy {
  defaultConfig {
    buildPython(resolvedBuildPython)
    version = requiredChaquopyPythonVersion
    pyc {
      src = true
      pip = true
      stdlib = true
    }
    pip {
      install("yt-dlp==$bundledYtDlpVersion")
      install("yt-dlp-ejs==$bundledYtDlpEjsVersion")
      install("certifi==$bundledCertifiVersion")
    }
  }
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
  // Unused dependency commented out to reduce APK size (no @Preview annotations in main sources):
  // implementation(libs.androidx.compose.ui.tooling.preview)
  
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.metrics.performance)
  implementation(libs.androidx.profileinstaller)
  implementation(libs.androidx.javascriptengine)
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

// Robolectric runtime jars for every SDK the tests use (@Config sdk 28/33/34/35), resolved by
// Gradle so tests never depend on a mid-run Maven download. Versions come from Robolectric
// 4.14.1's DefaultSdkProvider. One configuration per SDK: they share module coordinates, so a
// single configuration would collapse to one version under conflict resolution.
fun robolectricJarConfig(name: String) = configurations.create(name) {
  isCanBeConsumed = false
  isCanBeResolved = true
}
val robolectricDeps28 = robolectricJarConfig("robolectricDeps28")
val robolectricDeps33 = robolectricJarConfig("robolectricDeps33")
val robolectricDeps34 = robolectricJarConfig("robolectricDeps34")
val robolectricDeps35 = robolectricJarConfig("robolectricDeps35")
dependencies {
  robolectricDeps28("org.robolectric:android-all-instrumented:9-robolectric-4913185-2-i7")
  robolectricDeps33("org.robolectric:android-all-instrumented:13-robolectric-9030017-i7")
  robolectricDeps34("org.robolectric:android-all-instrumented:14-robolectric-10818077-i7")
  robolectricDeps35("org.robolectric:android-all-instrumented:15-robolectric-12650502-i7")
}
val copyRobolectricDeps by tasks.registering(Copy::class) {
  from(robolectricDeps28, robolectricDeps33, robolectricDeps34, robolectricDeps35)
  into(layout.buildDirectory.dir("robolectric-deps"))
}
tasks.withType<Test>().configureEach {
  dependsOn(copyRobolectricDeps)
}

// =========================================================================================
// Chaquopy Embedded Runtime Size Optimization (Zero Feature Loss)
// 1. Prunes ~920 non-music site extractors from bundled yt-dlp BEFORE Chaquopy compiles .pyc
//    and hashes requirements-common.imy, preserving all YouTube/YouTube Music/EJS/POT,
//    SoundCloud, Bandcamp, Mixcloud, Generic, and CommonProtocols extractors.
// 2. Prunes verified-unused desktop/developer/legacy-CJK modules from stdlib-*.imy BEFORE
//    generate*PythonBuildAssets writes build.json SHA-1 manifests.
// =========================================================================================
val keptYtDlpExtractorModules = setOf(
  "youtube",
  "soundcloud",
  "bandcamp",
  "mixcloud",
  "common",
  "commonmistakes",
  "commonprotocols",
  "generic",
  "unsupported",
)
val keptYtDlpExtractorFiles = setOf(
  "__init__.py",
  "_extractors.py",
  "extractors.py",
  "common.py",
  "commonmistakes.py",
  "commonprotocols.py",
  "generic.py",
  "unsupported.py",
  "soundcloud.py",
  "bandcamp.py",
  "mixcloud.py",
  // Transitive helper modules imported directly by yt_dlp core / downloaders:
  "afreecatv.py",
  "openload.py",
  "adobepass.py",
)

val prunedStdlibCommonPrefixes = listOf(
  "distutils/",
  "lib2to3/",
  "pydoc_data/",
  "xmlrpc/",
  "wsgiref/",
  "tkinter/",
  "idlelib/",
  "turtledemo/",
  "ensurepip/",
  "venv/",
  "test/",
  "curses/",
  "msilib/",
  "dbm/",
)
val prunedStdlibCommonModules = setOf(
  "pydoc", "doctest", "mailbox", "turtle", "imaplib", "poplib", "smtplib",
  "nntplib", "telnetlib", "ftplib", "smtpd", "cgi", "cgitb", "tabnanny",
  "trace", "timeit", "cProfile", "profile", "pstats", "sunau", "aifc",
  "wave", "chunk", "sndhdr", "imghdr", "xdrlib", "uu", "binhex",
  "_pydecimal", "decimal", "difflib",
)
val prunedStdlibAbiPrefixes = listOf(
  "_codecs_cn.", "_codecs_jp.", "_codecs_kr.", "_codecs_tw.", "_codecs_hk.", "_codecs_iso2022.",
  "_decimal.", "ossaudiodev.", "audioop.", "termios.", "_lsprof.", "_xxsubinterpreters.", "_testcapi.",
)

fun repackImyFiltered(imyFile: File, shouldDrop: (String) -> Boolean) {
  if (!imyFile.isFile || imyFile.length() == 0L) return
  val tmpFile = File(imyFile.parentFile, "${imyFile.name}.pruned.tmp")
  var droppedCount = 0
  ZipFile(imyFile).use { zin ->
    ZipOutputStream(tmpFile.outputStream().buffered()).use { zout ->
      zout.setLevel(Deflater.BEST_COMPRESSION)
      val entries = zin.entries()
      while (entries.hasMoreElements()) {
        val entry = entries.nextElement()
        if (shouldDrop(entry.name)) {
          droppedCount++
          continue
        }
        val outEntry = ZipEntry(entry.name).apply {
          time = entry.time
        }
        zout.putNextEntry(outEntry)
        if (!entry.isDirectory) {
          zin.getInputStream(entry).use { it.copyTo(zout) }
        }
        zout.closeEntry()
      }
    }
  }
  if (droppedCount > 0 || tmpFile.length() < imyFile.length()) {
    if (!tmpFile.renameTo(imyFile)) {
      tmpFile.copyTo(imyFile, overwrite = true)
      tmpFile.delete()
    }
  } else {
    tmpFile.delete()
  }
}

fun pruneYtDlpPipDirectory(pipCommonDir: File) {
  val extractorDir = File(pipCommonDir, "yt_dlp/extractor")
  if (!extractorDir.isDirectory) return

  extractorDir.listFiles()?.forEach { child ->
    val keep = if (child.isDirectory) {
      child.name == "youtube"
    } else {
      child.name in keptYtDlpExtractorFiles
    }
    if (!keep) {
      child.deleteRecursively()
    }
  }

  File(pipCommonDir, "yt_dlp/__pyinstaller").deleteRecursively()

  val extractorsIndex = File(extractorDir, "_extractors.py")
  if (extractorsIndex.isFile) {
    val keptOutput = StringBuilder("# flake8: noqa: F401\n")
    val lines = extractorsIndex.readLines()
    var i = 0
    val fromRegex = Regex("""^from \.([A-Za-z0-9_]+)\s+import\b""")
    while (i < lines.size) {
      val line = lines[i]
      val match = fromRegex.find(line)
      if (match != null) {
        val moduleName = match.groupValues[1]
        val keepBlock = moduleName in keptYtDlpExtractorModules
        val isMultiLine = line.contains("(") && !line.contains(")")
        if (keepBlock) keptOutput.appendLine(line)
        i++
        if (isMultiLine) {
          while (i < lines.size) {
            val cont = lines[i]
            if (keepBlock) keptOutput.appendLine(cont)
            i++
            if (cont.trimEnd().endsWith(")")) break
          }
        }
      } else {
        i++
      }
    }
    extractorsIndex.writeText(keptOutput.toString())
  }
}

tasks.configureEach {
  val taskName = name
  if (taskName.startsWith("install") && taskName.endsWith("PythonRequirements")) {
    val variantLower = taskName
      .removePrefix("install")
      .removeSuffix("PythonRequirements")
      .replaceFirstChar { it.lowercase() }
    inputs.property("auvelisYtDlpPruneVersion", "2")
    doLast {
      val pipCommonDir = layout.buildDirectory.dir("python/pip/$variantLower/common").get().asFile
      pruneYtDlpPipDirectory(pipCommonDir)
    }
  } else if (taskName.startsWith("generate") && taskName.endsWith("PythonMiscAssets")) {
    val variantLower = taskName
      .removePrefix("generate")
      .removeSuffix("PythonMiscAssets")
      .replaceFirstChar { it.lowercase() }
    inputs.property("auvelisStdlibPruneVersion", "1")
    doLast {
      val miscDir = layout.buildDirectory.dir("python/assets/misc/$variantLower/chaquopy").get().asFile
      if (miscDir.isDirectory) {
        repackImyFiltered(File(miscDir, "stdlib-common.imy")) { entryName ->
          prunedStdlibCommonPrefixes.any { entryName.startsWith(it) } ||
            (!entryName.contains("/") && entryName.substringBeforeLast(".") in prunedStdlibCommonModules)
        }
        miscDir.listFiles { f -> f.name.startsWith("stdlib-") && f.name != "stdlib-common.imy" && f.name.endsWith(".imy") }
          ?.forEach { abiImy ->
            repackImyFiltered(abiImy) { entryName ->
              prunedStdlibAbiPrefixes.any { entryName.startsWith(it) }
            }
          }
      }
    }
  }
}

