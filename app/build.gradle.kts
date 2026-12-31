import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.aistudio.tigerbeats.armaco"
    minSdk = 24
    targetSdk = 36
    versionCode = 19
    versionName = "1.2.11"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    val arm64Only = (project.findProperty("arm64Only")?.toString()?.toBoolean() == true)
    ndk {
      // Phone release builds pass -Parm64Only=true to halve APK size (~75-85 MB); default keeps x86_64 for AI Studio emulators.
      abiFilters.clear()
      if (arm64Only) {
        abiFilters += listOf("arm64-v8a")
      } else {
        abiFilters += listOf("arm64-v8a", "x86_64")
      }
    }
    val localEnvProps = Properties().apply {
      val envFile = rootProject.file(".env")
      if (envFile.isFile) envFile.inputStream().use { load(it) }
    }
    fun readBuildConfigSecret(key: String): String =
      (localEnvProps.getProperty(key) ?: System.getenv(key))
        .orEmpty()
        .trim()
        .removeSurrounding("\"")
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
    buildConfigField("String", "FIRESTORE_DATABASE_ID", "\"${readBuildConfigSecret("FIRESTORE_DATABASE_ID")}\"")
    buildConfigField("String", "RECAPTCHA_SITE_KEY", "\"${readBuildConfigSecret("RECAPTCHA_SITE_KEY")}\"")
    buildConfigField("String", "WAA_API_KEY", "\"${readBuildConfigSecret("WAA_API_KEY")}\"")
    buildConfigField("String", "FIREBASE_APPCHECK_DEBUG_TOKEN", "\"${readBuildConfigSecret("FIREBASE_APPCHECK_DEBUG_TOKEN")}\"")
  }

  androidResources {
    localeFilters += listOf(
      "en", "hi", "b+hi+Latn", "es", "fr", "de", "pt", "ru", "ar", "ja",
      "ko", "zh-rCN", "it", "tr", "in", "vi", "th", "bn", "ta", "te",
      "mr", "gu", "pa"
    )
  }

  packaging {
    jniLibs {
      pickFirsts += listOf(
        "lib/arm64-v8a/libc++_shared.so",
        "lib/x86_64/libc++_shared.so"
      )
      useLegacyPackaging = true
    }
    resources {
      excludes += setOf(
        "META-INF/LICENSE*",
        "META-INF/NOTICE*",
        "META-INF/DEPENDENCIES",
        "META-INF/*.kotlin_module",
        "DebugProbesKt.bin"
      )
    }
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      val keystorePath = System.getenv("DEBUG_KEYSTORE_PATH") ?: "${rootDir}/debug.keystore"
      val keystoreFile = file(keystorePath)
      val storePass = System.getenv("KEYSTORE_PASSWORD")
      val alias = System.getenv("KEY_ALIAS")
      val keyPass = System.getenv("KEY_PASSWORD")
      if (keystoreFile.isFile && !storePass.isNullOrBlank() && !alias.isNullOrBlank() && !keyPass.isNullOrBlank()) {
        storeFile = keystoreFile
        storePassword = storePass
        keyAlias = alias
        keyPassword = keyPass
      }
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Use secret/env-provided permanent signing when configured; otherwise fall back to AGP's local debug key.
      val debugSigning = signingConfigs.getByName("debugConfig")
      if (debugSigning.storeFile != null) {
        signingConfig = debugSigning
      }
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    isCoreLibraryDesugaringEnabled = true
  }
  buildFeatures {
    buildConfig = true
    compose = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        it.systemProperty(
          "robolectric.dependency.repo.url",
          "https://maven-central.storage-download.googleapis.com/maven2"
        )
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
  lint {
    abortOnError = false
    checkReleaseBuilds = false
    disable += setOf(
      "GradleDependency",
      "AndroidGradlePluginVersion",
      "NewerVersionAvailable",
      "UseKtx",
      "SetTextI18n",
      "IconLocation",
      "IconDuplicates",
      "UnusedResources"
    )
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
  ignoreList.add("FIRESTORE_DATABASE_ID")
  ignoreList.add("RECAPTCHA_SITE_KEY")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.activity.ktx)
  implementation(libs.androidx.appcompat)
  implementation(libs.androidx.browser)
  implementation(libs.androidx.webkit)
  implementation(libs.androidx.media)
  // implementation(libs.google.material)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  // implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  // implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  // implementation(libs.androidx.lifecycle.viewmodel.compose)
  // implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.work.runtime.ktx)
  // implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  implementation(libs.firebase.ai)
  implementation(libs.firebase.firestore)
  implementation(libs.firebase.auth)
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services)
  implementation(libs.googleid)
  implementation(libs.firebase.appcheck.recaptcha)
  debugImplementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  // implementation(libs.logging.interceptor)
  // implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
  implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.2")
  implementation(libs.youtubedl.library)
  implementation(libs.youtubedl.ffmpeg)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.exoplayer.hls)
  implementation(libs.androidx.media3.exoplayer.dash)
  implementation(libs.androidx.media3.datasource.okhttp)
  implementation(libs.play.services.auth)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  ksp(libs.androidx.room.compiler)
  // "ksp"(libs.moshi.kotlin.codegen)
}

// Authorize exact inline studio script hashes so injected markup cannot execute inline code.
abstract class GenerateStudioPolicyTask : DefaultTask() {
  @get:InputFile
  abstract val studioPage: RegularFileProperty

  @get:OutputDirectory
  abstract val policyDir: DirectoryProperty

  @TaskAction
  fun generate() {
    val html = studioPage.get().asFile.readText(Charsets.UTF_8).replace("\r\n", "\n")
    val scriptRegex = Regex("(?is)<script\\b([^>]*)>(.*?)</script>")
    val hashes = scriptRegex.findAll(html).mapNotNull { match ->
      val attrs = match.groupValues[1]
      val body = match.groupValues[2]
      if (!attrs.contains("src=") && body.trim().isNotEmpty()) {
        val digest = MessageDigest.getInstance("SHA-256")
          .digest(body.toByteArray(Charsets.UTF_8))
        "'sha256-" + Base64.getEncoder().encodeToString(digest) + "'"
      } else {
        null
      }
    }.toList()
    if (hashes.isEmpty()) {
      throw GradleException("No studio scripts found in index.html")
    }
    val dir = policyDir.get().asFile
    dir.mkdirs()
    val policy = "frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'; " +
      "script-src 'self' blob: " + hashes.joinToString(" ") + "; worker-src 'self' blob:"
    File(dir, "studio-policy.txt").writeText(policy, Charsets.UTF_8)
  }
}

val generateStudioPolicy = tasks.register<GenerateStudioPolicyTask>("generateStudioPolicy") {
  studioPage.set(layout.projectDirectory.file("src/main/assets/index.html"))
}

androidComponents {
  onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(
      generateStudioPolicy,
      GenerateStudioPolicyTask::policyDir
    )
  }
}

