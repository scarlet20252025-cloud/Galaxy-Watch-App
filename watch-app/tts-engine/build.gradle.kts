plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.scarlet.watchagent.ttsengine"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.scarlet.watchagent.ttsengine"
        minSdk = 34
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        ndk {
            abiFilters += "armeabi-v7a"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    androidResources {
        noCompress += listOf("onnx", "fst")
    }

    sourceSets {
        getByName("main") {
            // The shared xiao_ya voice model at repo assets/tts (not duplicated in Git).
            assets.srcDirs("src/main/assets", "../../assets/tts")
        }
    }
}

dependencies {
    implementation(files("../app/libs/sherpa-onnx-2.0.4.aar"))
}
