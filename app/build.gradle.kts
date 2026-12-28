import com.android.build.api.variant.FilterConfiguration
import io.gitlab.arturbosch.detekt.Detekt
import org.apache.commons.io.output.ByteArrayOutputStream
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI
import java.security.MessageDigest

plugins {
  alias(libs.plugins.ksp)
  alias(libs.plugins.android.application)
  alias(libs.plugins.jetbrains.kotlin.android)
  alias(libs.plugins.kotlin.compose.compiler)
  alias(libs.plugins.room)
  alias(libs.plugins.detekt)
  alias(libs.plugins.about.libraries)
  alias(libs.plugins.kotlinx.serialization)
}

android {
  namespace = "live.mehiz.mpvkt"
  compileSdk = 36

  defaultConfig {
    applicationId = "com.manicx100.mpvktfork"
    minSdk = 24
    targetSdk = 36
    versionCode = 12
    versionName = "12"

    vectorDrawables {
      useSupportLibrary = true
    }

    buildConfigField("String", "GIT_SHA", "\"${getCommitSha()}\"")
    buildConfigField("int", "GIT_COUNT", getCommitCount())
  }
  splits {
    abi {
      isEnable = true
      reset()
      include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
      isUniversalApk = true
    }
  }

  buildTypes {
    named("release") {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro",
      )
    }
    create("preview") {
      initWith(getByName("release"))

      signingConfig = signingConfigs["debug"]
      applicationIdSuffix = ".preview"
      versionNameSuffix = "-${getCommitCount()}"
    }
    named("debug") {
      applicationIdSuffix = ".debug"
      versionNameSuffix = "-${getCommitCount()}"
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  composeCompiler {
    includeSourceInformation = false
  }
  packaging {
    resources {
      excludes += setOf(
        "/META-INF/{AL2.0,LGPL2.1}",
        "/META-INF/androidx/**/LICENSE.txt",
        "/META-INF/*.version",
        "/DebugProbesKt.bin",
        "/kotlin-tooling-metadata.json",
        "/**/*.kotlin_builtins",
      )
    }
    // The project's libavcodec.so replaces the copy in mpv-android-lib.
    jniLibs.pickFirsts += "**/libavcodec.so"
  }
  val abiCodes = mapOf(
    "armeabi-v7a" to 1,
    "arm64-v8a" to 2,
    "x86" to 3,
    "x86_64" to 4,
  )
  androidComponents {
    onVariants { variant ->
      variant.outputs.forEach { output ->
        val abi = output.filters.find { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
        output.versionCode.set((output.versionCode.orNull ?: 0) * 10 + (abiCodes[abi] ?: 0))
      }
    }
  }
  androidResources {
    generateLocaleConfig = true
  }
  sourceSets {
    getByName("main") {
      jniLibs.srcDir(layout.buildDirectory.dir("generated/zigJniLibs"))
      jniLibs.srcDir(layout.buildDirectory.dir("generated/avcodec/jniLibs"))
    }
  }
}

val buildZigNativeLibs by tasks.registering {
  val zigSource = file("src/main/zig/mpvkt_native.zig")
  val outDir = layout.buildDirectory.dir("generated/zigJniLibs")
  inputs.file(zigSource)
  outputs.dir(outDir)

  doLast {
    val zigPath = System.getenv("PATH")?.split(File.pathSeparator)
      ?.map { File(it, "zig") }
      ?.firstOrNull { it.canExecute() }
      ?.absolutePath

    val sdkDir = android.sdkDirectory
    val ndkDir = File(sdkDir, "ndk").listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
    if (zigPath == null || ndkDir == null) {
      logger.warn("Zig or Android NDK not found; skipping native Zig acceleration build (Kotlin fallback active).")
      return@doLast
    }

    val hostTag = when {
      System.getProperty("os.name").lowercase().contains("mac") -> "darwin-x86_64"
      else -> "linux-x86_64"
    }
    val sysroot = File(ndkDir, "toolchains/llvm/prebuilt/$hostTag/sysroot")
    val libcTmpDir = layout.buildDirectory.dir("tmp/zigLibc").get().asFile.apply { mkdirs() }
    val abis = listOf(
      Triple("aarch64-linux-android.24", "aarch64-linux-android", "arm64-v8a"),
      Triple("arm-linux-androideabi.24", "arm-linux-androideabi", "armeabi-v7a"),
      Triple("x86_64-linux-android.24", "x86_64-linux-android", "x86_64"),
      Triple("x86-linux-android.24", "i686-linux-android", "x86"),
    )

    for ((zigTarget, ndkTriple, abi) in abis) {
      val abiOutDir = File(outDir.get().asFile, abi).apply { mkdirs() }
      val libDir = File(sysroot, "usr/lib/$ndkTriple/24")
      val libcFile = File(libcTmpDir, "libc_$abi.txt")
      libcFile.writeText(
        """
        include_dir=${sysroot.absolutePath}/usr/include
        sys_include_dir=${sysroot.absolutePath}/usr/include/$ndkTriple
        crt_dir=${libDir.absolutePath}
        msvc_lib_dir=
        kernel32_lib_dir=
        gcc_dir=
        """.trimIndent(),
      )
      exec {
        commandLine(
          zigPath,
          "build-lib",
          "-target",
          zigTarget,
          "-OReleaseFast",
          "-dynamic",
          "-fstrip",
          "-fno-unwind-tables",
          "--gc-sections",
          "--libc",
          libcFile.absolutePath,
          "-I",
          "${sysroot.absolutePath}/usr/include",
          "-L",
          libDir.absolutePath,
          "-lc",
          "-ldl",
          "-fsoname=libmpvkt_native.so",
          zigSource.absolutePath,
          "-femit-bin=${File(abiOutDir, "libmpvkt_native.so").absolutePath}",
        )
      }
    }
  }
}

// libavcodec with dav1d 1.6.0. Build it from source with native/avcodec/build.sh
// and pass -PavcodecArchive=/absolute/path/libavcodec.tar.xz to use a local copy.
val avcodecVersion = "12"
val avcodecSha256 = "22199e400388f1fe28c9c18c0f731a5519da4a2daaf1e85bb8cfadc076ea5eef"
val fetchAvcodec by tasks.registering {
  val localArchive = providers.gradleProperty("avcodecArchive")
  val outDir = layout.buildDirectory.dir("generated/avcodec")
  inputs.property("sha256", avcodecSha256)
  inputs.property("localArchive", localArchive.orElse(""))
  outputs.dir(outDir)

  doLast {
    val archive = localArchive.map(::File).getOrElse(File(temporaryDir, "libavcodec.tar.xz"))
    if (!localArchive.isPresent) {
      val url = "https://github.com/MANICX100/mpvKt-fork/releases/download/v$avcodecVersion/libavcodec.tar.xz"
      URI(url).toURL().openStream().use { input -> archive.outputStream().use(input::copyTo) }
      val digest = MessageDigest.getInstance("SHA-256").digest(archive.readBytes())
      val actual = digest.joinToString("") { "%02x".format(it) }
      check(actual == avcodecSha256) { "Checksum mismatch for $url: $actual" }
    }
    exec { commandLine("tar", "-xJf", archive.absolutePath, "-C", outDir.get().asFile.absolutePath) }
  }
}

tasks.named("preBuild") {
  dependsOn(buildZigNativeLibs, fetchAvcodec)
}

kotlin {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_17)
    freeCompilerArgs.addAll("-Xwhen-guards", "-Xcontext-parameters")
  }
}

room {
  schemaDirectory("$projectDir/schemas")
}

dependencies {
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.ui)
  implementation(libs.androidx.ui.graphics)
  implementation(libs.androidx.material3.android)
  implementation(libs.androidx.ui.tooling.preview)
  debugImplementation(libs.androidx.ui.tooling)
  implementation(libs.bundles.compose.navigation3)
  implementation(libs.androidx.material3.icons.extended)
  implementation(libs.androidx.compose.animation.graphics)
  implementation(libs.androidx.documentfile)
  implementation(libs.mediasession)
  implementation(libs.saveable)

  implementation(libs.mpv.lib)

  implementation(platform(libs.koin.bom))
  implementation(libs.bundles.koin)

  implementation(libs.seeker)
  implementation(libs.compose.prefs)
  implementation(libs.bundles.about.libs)

  implementation(libs.room.runtime)
  ksp(libs.room.compiler)
  implementation(libs.room.ktx)

  detektPlugins(libs.detekt.rules.compose)
  detektPlugins(libs.detekt.formatter)

  implementation(libs.kotlinx.immutable.collections)
  implementation(libs.kotlinx.serialization.core)
  implementation(libs.truetype.parser)
  implementation(libs.fsaf)
}

detekt {
  parallel = true
  allRules = false
  buildUponDefaultConfig = true
  config.setFrom("$rootDir/config/detekt/detekt.yml")
}

tasks.withType<Detekt>().configureEach {
  setSource(files(project.projectDir))
  exclude("**/build/**")
  reports {
    html.required.set(true)
    md.required.set(true)
  }
}

fun getCommitCount(): String = runCommand("git rev-list --count HEAD")
fun getCommitSha(): String = runCommand("git rev-parse --short HEAD")
fun runCommand(command: String): String {
  val stdOut = ByteArrayOutputStream()
  exec {
    commandLine = command.split(' ')
    standardOutput = stdOut
  }
  return String(stdOut.toByteArray()).trim()
}

aboutLibraries {
  excludeFields = arrayOf("generated")
}
