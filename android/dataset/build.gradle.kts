plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(21) }

dependencies {
    testImplementation(libs.kotlin.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.zstd.jni)
    testImplementation(libs.serialization.json)
    testRuntimeOnly(libs.junit.launcher)
}

tasks.test {
    useJUnitPlatform()
    // The conformance tests check written datasets with the Python reference tools (uv run
    // check-dataset), from the repository root. They are skipped where uv isn't installed.
    systemProperty("slamdunk.repoRoot", rootDir.parentFile.absolutePath)
    environment("PATH", System.getenv("PATH") ?: "")
    inputs.dir(rootDir.resolve("../slam_dunk_dataset/src"))
    maxHeapSize = "1g"
}
