plugins {
    `kotlin-dsl`
}

dependencies {
    compileOnly(libs.android.gradle.api)
}

gradlePlugin {
    plugins {
        create("designTokens") {
            id = "vamr.design.tokens"
            implementationClass = "DesignTokensPlugin"
        }
        create("designAndroid") {
            id = "vamr.design.android"
            implementationClass = "DesignAndroidPlugin"
        }
    }
}
