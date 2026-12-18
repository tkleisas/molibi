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

rootProject.name = "Molibi"

include(":core")
include(":composeApp")

// Speech libraries vendored from the Athina workspace (Cohere STT + Supertonic TTS).
include(":libs:speech-core")
project(":libs:speech-core").projectDir = file("speech/core")
include(":libs:speech-stt")
project(":libs:speech-stt").projectDir = file("speech/stt")
include(":libs:speech-tts")
project(":libs:speech-tts").projectDir = file("speech/tts")
