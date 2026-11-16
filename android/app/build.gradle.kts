plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("vamr.design.android")
}

android {
    namespace = "ch.vamr.recorder"
    compileSdk = 37

    defaultConfig {
        applicationId = "ch.vamr.recorder"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // OpenCV's native library is large, so the app carries it for phones' processors only;
        // -Pemulator builds it for an emulator on a PC instead.
        ndk { abiFilters += if (providers.gradleProperty("emulator").isPresent) listOf("x86_64") else listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":calibration"))
    implementation(project(":core"))
    implementation(project(":dataset"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.print)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    // The Android build of zstd-jni: the aar, with native libraries for each ABI.
    implementation(libs.zstd.jni) { artifact { type = "aar" } }
}
