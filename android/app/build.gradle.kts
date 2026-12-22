plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("slamdunk.design.android")
}

// The version comes from the release tag (v1.2.3 → -Pslamdunk.versionName=1.2.3, see
// .github/workflows/release-android.yml). versionCode follows from it, so every release installs as
// an update of the one before: 1.2.3 → 10203 (so minor and patch stay below 100).
val appVersionName = providers.gradleProperty("slamdunk.versionName").getOrElse("0.0.0-dev")
val appVersionCode = Regex("""(\d{1,3})\.(\d{1,2})\.(\d{1,2})""").matchEntire(appVersionName.removeSuffix("-dev"))
    ?.destructured?.let { (major, minor, patch) -> major.toInt() * 10000 + minor.toInt() * 100 + patch.toInt() }
    ?.coerceAtLeast(1)
    ?: error("slamdunk.versionName must be like 1.2.3, with minor and patch below 100: $appVersionName")

// Release signing, from the environment (the release workflow sets these from the repository's
// secrets). Without them, assembleRelease still builds, unsigned.
val releaseKeystore = providers.environmentVariable("SLAM_DUNK_KEYSTORE_FILE").orNull
val releaseKeystorePassword = providers.environmentVariable("SLAM_DUNK_KEYSTORE_PASSWORD").orNull

android {
    namespace = "io.github.slam_dunk_app.slamdunk"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.slam_dunk_app.slamdunk"
        minSdk = 29
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // OpenCV's native library is large, so the app carries it for phones' processors only;
        // -Pemulator builds it for an emulator on a PC instead.
        ndk { abiFilters += if (providers.gradleProperty("emulator").isPresent) listOf("x86_64") else listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        if (releaseKeystore != null && releaseKeystorePassword != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = releaseKeystorePassword
                keyAlias = "vamr-recorder"
                keyPassword = releaseKeystorePassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    testOptions {
        // OpenCV's loader logs through Android's Log, which unit tests only have as a stub.
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.useJUnitPlatform {
                // The calibration benchmark (calibration_sim/) runs when it names a simulated recording.
                val asked = listOf("VAMR_SIM", "VAMR_SIM_BOARD").any { name -> System.getenv(name) != null }
                if (!asked) excludeTags("on-demand")
            }
            // It needs OpenCV's native library built for this computer; the app's is built for phones.
            System.getenv("VAMR_OPENCV_NATIVE")?.let { dir -> it.systemProperty("java.library.path", dir) }
            if (System.getenv("VAMR_SIM") != null || System.getenv("VAMR_SIM_BOARD") != null) {
                it.maxHeapSize = "3g"
                it.testLogging.showStandardStreams = true
                it.outputs.upToDateWhen { false }
            }
        }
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
    testImplementation(libs.opencv)
    testImplementation(libs.kotlin.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    // Finds the hub's pairing code in the camera's frames (transfer/CodeScanner.kt). Apache 2.0.
    implementation(libs.zxing.cpp)
}
