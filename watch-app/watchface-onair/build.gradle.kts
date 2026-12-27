plugins {
    id("com.android.application")
}

android {
    namespace = "com.scarlet.watchagent.watchface.onair"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.scarlet.watchagent.watchface.onair"
        minSdk = 34
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }
}
