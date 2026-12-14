// FFmpeg decoders for Media3: Media3's decoder_ffmpeg (audio, Apache-2.0) plus Candela's own
// software video decoder. The FFmpeg static libraries are built by scripts/build-ffmpeg.sh, which
// preBuild runs automatically the first time.
plugins {
    alias(libs.plugins.android.library)
}

kotlin {
    jvmToolchain(21)
}

android {
    namespace = "androidx.media3.decoder.ffmpeg"
    compileSdk = libs.versions.android.compile.sdk.get().toInt()
    ndkVersion = libs.versions.android.ndk.get()

    defaultConfig {
        minSdk = libs.versions.android.min.sdk.get().toInt()
        consumerProguardFiles("proguard-rules.txt")
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/jni/CMakeLists.txt")
            version = "3.30.5"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    lint {
        disable += "UnsafeOptInUsageError"
    }
}

val buildFfmpeg = tasks.register<Exec>("buildFfmpeg") {
    description = "Builds the FFmpeg static libraries (scripts/build-ffmpeg.sh)."
    val ffmpegLibs = layout.projectDirectory.file("src/main/jni/ffmpeg/android-libs/arm64-v8a/libavcodec.a").asFile
    workingDir = rootDir
    commandLine("bash", "scripts/build-ffmpeg.sh")
    onlyIf("FFmpeg libraries are missing") { !ffmpegLibs.exists() }
}

tasks.named("preBuild") { dependsOn(buildFfmpeg) }

dependencies {
    api(libs.media3.decoder)
    implementation(libs.media3.exoplayer)
    implementation(libs.androidx.annotation)
    compileOnly(libs.checker.qual)
}
