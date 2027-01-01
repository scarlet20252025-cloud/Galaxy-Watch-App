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

rootProject.name = "WatchAgent"
include(":app")
include(":watchface")
include(":watchface-gbc")
include(":tts-engine")
include(":watchface-onair")
include(":phone-companion")
