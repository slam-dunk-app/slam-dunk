plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.android.sdk.common)
}

gradlePlugin {
    plugins {
        create("design") {
            id = "vamr.design"
            implementationClass = "DesignPlugin"
        }
    }
}
