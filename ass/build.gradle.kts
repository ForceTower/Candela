// ASS / SSA subtitles rendered by libass (with FreeType, FriBidi and HarfBuzz), built from source
// for every ABI by CMake. scripts/fetch-libass.sh fetches the pinned sources; preBuild runs it the
// first time.
plugins {
    alias(libs.plugins.android.library)
}

kotlin {
    jvmToolchain(21)
}

android {
    namespace = "dev.forcetower.candela.ass"
    compileSdk = libs.versions.android.compile.sdk.get().toInt()
    ndkVersion = libs.versions.android.ndk.get()

    defaultConfig {
        minSdk = libs.versions.android.min.sdk.get().toInt()
        consumerProguardFiles("proguard-rules.txt")
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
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

val fetchLibass = tasks.register<Exec>("fetchLibass") {
    description = "Fetches libass, FreeType, FriBidi and HarfBuzz sources (scripts/fetch-libass.sh)."
    val marker = layout.projectDirectory.file("src/main/cpp/third_party/libass/.fetched").asFile
    workingDir = rootDir
    commandLine("bash", "scripts/fetch-libass.sh")
    onlyIf("libass sources are missing") { !marker.exists() }
}

tasks.named("preBuild") { dependsOn(fetchLibass) }

dependencies {
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.extractor)
    implementation(libs.okhttp)
    implementation(libs.androidx.annotation)
}
