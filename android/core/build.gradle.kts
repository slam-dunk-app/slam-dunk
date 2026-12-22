plugins {
    alias(libs.plugins.kotlin.jvm)
    id("slamdunk.design.tokens")
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(libs.serialization.json)
    testImplementation(libs.kotlin.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    // The tests read the design's scenarios and, for the token conformance check, the canonical
    // tokens the design writes (npm run tokens).
    systemProperty("slamdunk.design", rootDir.resolve("../design").canonicalPath)
    inputs.file(rootDir.resolve("../design/scenarios.json"))
}
