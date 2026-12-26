plugins {
    id("com.android.application")
}

android {
    namespace = "com.scarlet.watchagent.watchface.gbc"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.scarlet.watchagent.watchface.gbc"
        minSdk = 34
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    flavorDimensions += "character"
    productFlavors {
        create("nina") {
            dimension = "character"
            applicationIdSuffix = ".nina"
        }
        create("tomo") {
            dimension = "character"
            applicationIdSuffix = ".tomo"
        }
        create("rupa") {
            dimension = "character"
            applicationIdSuffix = ".rupa"
        }
        create("subaru") {
            dimension = "character"
            applicationIdSuffix = ".subaru"
        }
        create("momoka") {
            dimension = "character"
            applicationIdSuffix = ".momoka"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
}
