plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    // Optional: point at a directory of Annex-B .hevc samples to run the end-to-end conversion test.
    systemProperty("dovi.sampleDir", providers.gradleProperty("dovi.sampleDir").getOrElse(""))
    testLogging {
        events("failed")
        showStandardStreams = true
    }
}
