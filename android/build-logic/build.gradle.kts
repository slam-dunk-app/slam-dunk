plugins {
    `kotlin-dsl`
}

dependencies {
    compileOnly(libs.android.gradle.api)
}

gradlePlugin {
    plugins {
        create("designTokens") {
            id = "slamdunk.design.tokens"
            implementationClass = "DesignTokensPlugin"
        }
        create("designAndroid") {
            id = "slamdunk.design.android"
            implementationClass = "DesignAndroidPlugin"
        }
    }
}
