plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.slam_dunk_app.calibration"
    compileSdk = 37

    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    testOptions {
        unitTests.all {
            it.useJUnitPlatform {
                // Tests on a run from a phone, or that only print comparisons, run when the
                // environment variable they read is set. Otherwise they'd be skipped, and CI takes
                // a skipped test for a broken setup.
                val asked = listOf("CALIBRATION_RECORDING", "VAMR_RUN", "VAMR_REAL_DATA", "VAMR_EXPERIMENTS").any { name -> System.getenv(name) != null }
                if (!asked) excludeTags("on-demand")
            }
        }
    }
}

kotlin { jvmToolchain(21) }

dependencies {
    api(project(":dataset"))
    implementation(libs.opencv)
    implementation(libs.serialization.json)
    testImplementation(libs.kotlin.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
