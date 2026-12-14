plugins {
    alias(libs.plugins.android.library)
}

kotlin {
    jvmToolchain(21)
}

android {
    namespace = "dev.forcetower.candela.player"
    compileSdk = libs.versions.android.compile.sdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.android.min.sdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    lint {
        // Media3's @UnstableApi surface is used deliberately (renderers, extractors, codecs).
        disable += "UnsafeOptInUsageError"
    }
}

dependencies {
    api(project(":dovi"))
    api(libs.media3.exoplayer)
    api(libs.media3.datasource.okhttp)
    api(libs.kotlinx.coroutines.android)
    implementation(project(":ffmpeg"))
    api(project(":ass"))
    implementation(libs.media3.inspector.frame)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.junit)
}
