pluginManagement {
    repositories {
        google()
        // Google's official Maven Central mirror avoids HTTP 429 rate limits on shared CI IPs.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "VideoTranscriber"

include(":core")
include(":cli")
include(":composeApp")

// Speech libraries vendored from the Athina workspace (LocalSpeechRecognition),
// extended with word timestamps and Silero VAD.
include(":libs:speech-core")
project(":libs:speech-core").projectDir = file("speech/core")
include(":libs:speech-stt")
project(":libs:speech-stt").projectDir = file("speech/stt")
