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
    systemProperty("dovi.p5FrameDir", providers.gradleProperty("dovi.p5FrameDir").getOrElse(""))
    systemProperty("dovi.p8FrameDir", providers.gradleProperty("dovi.p8FrameDir").getOrElse(""))
    maxHeapSize = "2g"
    testLogging {
        events("failed")
        showStandardStreams = true
    }
}
