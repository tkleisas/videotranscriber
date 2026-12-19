pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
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
