import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.library")
}

val moduleDir = project.projectDir
val isWindows = System.getProperty("os.name").lowercase().contains("win")
val hostArch = System.getProperty("os.arch").lowercase()
val archName = if (hostArch.contains("aarch64") || hostArch.contains("arm64")) "arm64" else "x64"
val platformResourceDir = if (isWindows) "windows-$archName" else "linux-$archName"
val desktopNative = moduleDir.resolve(if (isWindows) "build/native-windows/cohere_jni.dll" else "build/native-desktop/libcohere_jni.so")
val androidNative = moduleDir.resolve("build/generated/jniLibs/arm64-v8a/libcohere_jni.so")
val desktopResourcesDir = layout.buildDirectory.dir("generated/native-resources/main")

val buildNativeDesktop = tasks.register<Exec>("buildNativeDesktop") {
    group = "native"
    description = "Builds transcribe.cpp wrapper (libcohere_jni.so on Linux, cohere_jni.dll on Windows)"
    workingDir = moduleDir
    val javaHome = System.getProperty("java.home")
    if (isWindows) {
        commandLine("powershell", "-ExecutionPolicy", "Bypass", "-File", "scripts/build-native.ps1")
        environment("JAVA_HOME", javaHome)
    } else {
        commandLine("bash", "scripts/build-native.sh", "desktop")
        environment("JAVA_HOME", System.getenv("JAVA_HOME") ?: javaHome)
    }
    inputs.file(moduleDir.resolve("native/cohere_jni.cpp"))
    inputs.file(moduleDir.resolve("native/CMakeLists.txt"))
    inputs.file(moduleDir.resolve("scripts/build-native.sh"))
    inputs.file(moduleDir.resolve("scripts/build-native.ps1"))
    outputs.file(desktopNative)
}

val buildNativeAndroid = tasks.register<Exec>("buildNativeAndroid") {
    group = "native"
    description = "Builds libcohere_jni.so for Android (arm64-v8a)"
    workingDir = moduleDir
    environment("ANDROID_SDK_ROOT", System.getenv("ANDROID_SDK_ROOT") ?: System.getProperty("user.home") + "/Android/Sdk")
    environment("JAVA_HOME", System.getenv("JAVA_HOME") ?: System.getProperty("java.home"))
    commandLine("bash", "scripts/build-native.sh", "android", "arm64-v8a")
    inputs.file(moduleDir.resolve("native/cohere_jni.cpp"))
    inputs.file(moduleDir.resolve("native/CMakeLists.txt"))
    inputs.file(moduleDir.resolve("scripts/build-native.sh"))
    outputs.file(androidNative)
    onlyIf { !isWindows || androidNative.exists() }
}

val copyDesktopNative = tasks.register<Copy>("copyDesktopNative") {
    group = "native"
    dependsOn(buildNativeDesktop)
    from(desktopNative)
    into(desktopResourcesDir.map { it.dir("native/$platformResourceDir") })
}

kotlin {
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    sourceSets {
        val jvmCommonMain by creating { dependsOn(commonMain.get()) }
        commonMain.dependencies {
            api(project(":libs:speech-core"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        val desktopMain by getting {
            dependsOn(jvmCommonMain)
            resources.srcDir(desktopResourcesDir)
        }
        getByName("androidMain").dependsOn(jvmCommonMain)
        commonTest.dependencies { implementation(kotlin("test")) }
        getByName("desktopTest").dependencies { implementation(kotlin("test")) }
    }
}

android {
    namespace = "com.tkleisas.athina.speech.stt"
    compileSdk = 36
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.matching { it.name == "desktopProcessResources" }.configureEach {
    dependsOn(copyDesktopNative)
}

tasks.matching { it.name == "preBuild" || it.name == "preReleaseBuild" }.configureEach {
    dependsOn(buildNativeAndroid)
}
