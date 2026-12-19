import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.util.Properties

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

fun gitOutput(vararg args: String): String? = try {
    val process = ProcessBuilder(listOf("git") + args)
        .directory(rootProject.projectDir)
        .redirectErrorStream(true)
        .start()
    val out = process.inputStream.bufferedReader().readText().trim()
    process.waitFor()
    if (process.exitValue() == 0) out.takeIf { it.isNotEmpty() } else null
} catch (_: Throwable) {
    null
}

val appVersion = (project.findProperty("appVersion") as String?)?.takeIf { it.isNotBlank() }
    ?: gitOutput("describe", "--tags", "--abbrev=0")
    ?: "0.1.0"
val shortHash = gitOutput("rev-parse", "--short", "HEAD") ?: ""
val numericVersion = Regex("(\\d+\\.\\d+\\.\\d+)").find(appVersion)?.groupValues?.get(1) ?: "0.1.0"
val bundleModels = (project.findProperty("bundleModels") as String?)?.equals("true", ignoreCase = true) == true

// Small generated constants shared by Android and desktop entry points.
val buildInfoDir = layout.buildDirectory.dir("generated/buildinfo/kotlin").get().asFile
run {
    val dir = File(buildInfoDir, "com/tkleisas/videotranscriber/app")
    dir.mkdirs()
    File(dir, "BuildInfo.kt").writeText(
        """
        package com.tkleisas.videotranscriber.app

        object BuildInfo {
            const val version: String = "$appVersion"
            const val shortHash: String = "$shortHash"
        }
        """.trimIndent() + "\n",
    )
}

// `-PbundleModels=true` copies the model weights from ./models into the desktop
// app resources (resources/common/models) so packaged builds run out of the box.
// Without the flag the synced copy is removed so packages stay lean.
val legalFiles = listOf("LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md")

val syncBundledDesktopModels = tasks.register("syncBundledDesktopModels") {
    val modelsDir = rootProject.file("models")
    val target = rootProject.file("resources/common/models")
    val legalTarget = rootProject.file("resources/common/legal")
    val bundle = bundleModels
    inputs.property("bundleModels", bundle)
    doLast {
        target.deleteRecursively()
        if (bundle) {
            val cohere = File(modelsDir, "cohere-nano/cohere-nano-Q8_0.gguf")
            val vad = File(modelsDir, "silero-vad-v6.2-F32.gguf")
            if (cohere.isFile) {
                val dest = File(target, "cohere-nano/cohere-nano-Q8_0.gguf")
                dest.parentFile.mkdirs()
                cohere.copyTo(dest, overwrite = true)
            }
            if (vad.isFile) {
                target.mkdirs()
                vad.copyTo(File(target, "silero-vad-v6.2-F32.gguf"), overwrite = true)
            }
        }
        legalTarget.deleteRecursively()
        legalTarget.mkdirs()
        for (name in legalFiles) {
            val src = rootProject.file(name)
            if (src.isFile) src.copyTo(File(legalTarget, name), overwrite = true)
        }
    }
}

// `-PbundleModels=true` also copies the weights into APK assets (uncompressed,
// unpacked to app storage on first launch).
val bundledAssetsDir = File(layout.buildDirectory.get().asFile, "generated/bundled-assets")
val syncBundledAndroidModels = tasks.register("syncBundledAndroidModels") {
    val modelsDir = rootProject.file("models")
    val outModels = File(bundledAssetsDir, "models")
    val bundle = bundleModels
    inputs.property("bundleModels", bundle)
    doLast {
        outModels.deleteRecursively()
        if (bundle) {
            outModels.mkdirs()
            val cohere = File(modelsDir, "cohere-nano/cohere-nano-Q8_0.gguf")
            val vad = File(modelsDir, "silero-vad-v6.2-F32.gguf")
            if (cohere.isFile) cohere.copyTo(File(outModels, "cohere-nano-Q8_0.gguf"), overwrite = true)
            if (vad.isFile) vad.copyTo(File(outModels, "silero-vad-v6.2-F32.gguf"), overwrite = true)
        }
        val legalOut = File(bundledAssetsDir, "legal")
        legalOut.deleteRecursively()
        legalOut.mkdirs()
        for (name in legalFiles) {
            val src = rootProject.file(name)
            if (src.isFile) src.copyTo(File(legalOut, name), overwrite = true)
        }
    }
}

kotlin {
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    sourceSets {
        val jvmCommonMain by creating {
            dependsOn(commonMain.get())
            kotlin.srcDir(buildInfoDir)
            dependencies {
                implementation(compose.runtime)
                implementation(compose.foundation)
                implementation(compose.ui)
                implementation("org.jetbrains.compose.material3:material3:1.9.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
                implementation(project(":core"))
                implementation(project(":libs:speech-core"))
                implementation(project(":libs:speech-stt"))
            }
        }
        val androidMain by getting {
            dependsOn(jvmCommonMain)
            dependencies {
                implementation("androidx.activity:activity-compose:1.9.3")
                implementation("androidx.core:core-ktx:1.15.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
            }
        }
        val desktopMain by getting {
            dependsOn(jvmCommonMain)
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
            }
        }
        commonTest.dependencies { implementation(kotlin("test")) }
        getByName("desktopTest").dependencies { implementation(kotlin("test")) }
    }
}

android {
    namespace = "com.tkleisas.videotranscriber"
    compileSdk = 36
    // Pin the NDK so AGP strips debug symbols from libcohere_jni.so (51 MB -> ~3.8 MB).
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.tkleisas.videotranscriber"
        minSdk = 29
        targetSdk = 36
        versionCode = numericVersion.split(".").let { parts ->
            (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 10000 +
                (parts.getOrNull(1)?.toIntOrNull() ?: 1) * 100 +
                (parts.getOrNull(2)?.toIntOrNull() ?: 0)
        }
        versionName = appVersion.removePrefix("v")
        ndk { abiFilters += "arm64-v8a" }
    }

    sourceSets.getByName("main") {
        manifest.srcFile("src/androidMain/AndroidManifest.xml")
        res.srcDirs("src/androidMain/res")
        assets.srcDirs("src/androidMain/assets", bundledAssetsDir)
        jniLibs.srcDir("../speech/stt/build/generated/jniLibs")
    }

    androidResources {
        noCompress += listOf("gguf")
    }

    signingConfigs {
        create("release") {
            // Release signing key: environment variables (CI) take precedence,
            // then ~/.videotranscriber/keystore.properties, then the debug keystore fallback.
            val props = Properties()
            val propsFile = File(System.getProperty("user.home"), ".videotranscriber/keystore.properties")
            if (propsFile.isFile) propsFile.inputStream().use { props.load(it) }
            fun value(envName: String, propName: String): String? =
                System.getenv(envName)?.takeIf { it.isNotBlank() }
                    ?: props.getProperty(propName)?.takeIf { it.isNotBlank() }
            val keystorePath = value("VIDEOTRANSCRIBER_KEYSTORE", "storeFile")
            if (keystorePath != null && File(keystorePath).isFile) {
                storeFile = File(keystorePath)
                storePassword = value("VIDEOTRANSCRIBER_KEYSTORE_PASSWORD", "storePassword")
                keyAlias = value("VIDEOTRANSCRIBER_KEY_ALIAS", "keyAlias")
                keyPassword = value("VIDEOTRANSCRIBER_KEY_PASSWORD", "keyPassword")
            } else {
                val debugKeystore = File(System.getProperty("user.home"), ".android/debug.keystore")
                if (debugKeystore.isFile) {
                    storeFile = debugKeystore
                    storePassword = "android"
                    keyAlias = "androiddebugkey"
                    keyPassword = "android"
                }
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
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
    lint {
        // Android Lint bundles an older Kotlin metadata reader than Kotlin 2.3.20.
        checkReleaseBuilds = false
        abortOnError = false
    }
    packaging {
        jniLibs { useLegacyPackaging = false }
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

tasks.matching { it.name == "preBuild" || it.name == "preReleaseBuild" }.configureEach {
    dependsOn(":libs:speech-stt:buildNativeAndroid", syncBundledAndroidModels)
}

compose.desktop {
    application {
        mainClass = "com.tkleisas.videotranscriber.app.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Msi)
            packageName = "VideoTranscriber"
            packageVersion = numericVersion
            description = "VideoTranscriber — offline audio/video transcription and SRT subtitles with Cohere Transcribe 2 Nano"
            vendor = "Tasos Kleisas"
            modules("java.desktop", "java.logging", "jdk.unsupported")
            appResourcesRootDir.set(project.layout.projectDirectory.dir("../resources"))
            linux {
                packageName = "videotranscriber"
                shortcut = true
                menuGroup = "AudioVideo"
                iconFile.set(project.file("../resources/common/icon.png"))
            }
            windows {
                packageName = "VideoTranscriber"
                menuGroup = "AudioVideo"
                shortcut = true
                dirChooser = true
                iconFile.set(project.file("../resources/common/icon.ico"))
                upgradeUuid = "9d6c1a2e-7b4f-4b8e-a3c1-5c2d8f7e6a10"
            }
        }
    }
}

tasks.matching {
    it.name == "run" || it.name == "createDistributable" || it.name == "packageDeb" ||
        it.name == "packageMsi" || it.name == "packageDistributionForCurrentOS" || it.name == "prepareAppResources"
}.configureEach {
    dependsOn(syncBundledDesktopModels)
}

tasks.matching { it.name == "run" }.configureEach {
    if (this is JavaExec) {
        workingDir = rootProject.projectDir
        jvmArgs("-Xmx3g")
    }
}
