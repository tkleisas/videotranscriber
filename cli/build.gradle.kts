import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val appVersion = (project.findProperty("appVersion") as String?)?.takeIf { it.isNotBlank() } ?: "0.1.0"

application {
    mainClass.set("com.tkleisas.videotranscriber.cli.MainKt")
    applicationName = "videotranscriber"
    applicationDefaultJvmArgs = listOf("-Xmx2g")
}

val buildInfoDir = layout.buildDirectory.dir("generated/buildinfo/kotlin")

val generateBuildInfo = tasks.register("generateBuildInfo") {
    val outDir = buildInfoDir.get().asFile
    val version = appVersion
    outputs.dir(outDir)
    doLast {
        val dir = File(outDir, "com/tkleisas/videotranscriber/cli")
        dir.mkdirs()
        File(dir, "BuildInfo.kt").writeText(
            "package com.tkleisas.videotranscriber.cli\n\n" +
                "object BuildInfo {\n    const val version: String = \"$version\"\n}\n",
        )
    }
}

kotlin.sourceSets["main"].kotlin.srcDir(buildInfoDir)
tasks.named("compileKotlin") { dependsOn(generateBuildInfo) }

dependencies {
    implementation(project(":core"))
    implementation(project(":libs:speech-core"))
    implementation(project(":libs:speech-stt"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}

tasks.matching { it.name == "run" }.configureEach {
    dependsOn(":libs:speech-stt:copyDesktopNative")
    if (this is JavaExec) {
        workingDir = rootProject.projectDir
    }
}

// `-PbundleModels=true` ships the model weights and the bundled ffmpeg/ffprobe
// binaries (resources/common/bin) inside the installDist / distribution archives.
val bundleModels = (project.findProperty("bundleModels") as String?)?.equals("true", ignoreCase = true) == true

distributions {
    main {
        contents {
            if (bundleModels) {
                val modelsDir = rootProject.file("models")
                if (modelsDir.isDirectory) {
                    from(modelsDir) {
                        into("models")
                        exclude("**/*.part")
                    }
                }
                val binDir = rootProject.file("resources/common/bin")
                if (binDir.isDirectory) {
                    from(binDir) { into("bin") }
                }
            }
            val license = rootProject.file("LICENSE")
            if (license.isFile) from(license) { into("") }
            val notice = rootProject.file("NOTICE")
            if (notice.isFile) from(notice) { into("") }
            val notices = rootProject.file("THIRD_PARTY_NOTICES.md")
            if (notices.isFile) from(notices) { into("") }
        }
    }
}
