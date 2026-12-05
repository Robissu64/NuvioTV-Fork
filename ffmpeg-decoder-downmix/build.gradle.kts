import java.util.Properties

plugins {
    id("com.android.library")
}

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        load(localPropertiesFile.inputStream())
    }
}

fun localPath(name: String): String? {
    return providers.environmentVariable(name).orNull
        ?: localProperties.getProperty(name)
}

val ffmpegSourceDir = localPath("FFMPEG_SOURCE_DIR")
val ffmpegBuildDir = localPath("FFMPEG_BUILD_DIR")
check(!ffmpegSourceDir.isNullOrBlank() && !ffmpegBuildDir.isNullOrBlank()) {
    "Center Test requires FFMPEG_SOURCE_DIR and FFMPEG_BUILD_DIR. Do not use the original prebuilt decoder."
}
// Optional ABI limit for local builds, e.g. -PnuvioAbi=armeabi-v7a (same property as :app).
val nuvioAbis = providers.gradleProperty("nuvioAbi").orNull
    ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
    ?: listOf("armeabi-v7a", "arm64-v8a")

android {
    namespace = "androidx.media3.decoder.ffmpeg"
    compileSdk = 36
    ndkVersion = "29.0.14206865"

    defaultConfig {
        minSdk = 24
        ndk { abiFilters += nuvioAbis }
        consumerProguardFiles("consumer-rules.pro")

        externalNativeBuild {
            cmake {
                if (!ffmpegSourceDir.isNullOrBlank() && !ffmpegBuildDir.isNullOrBlank()) {
                    arguments += listOf(
                        "-DFFMPEG_SOURCE_DIR=$ffmpegSourceDir",
                        "-DFFMPEG_BUILD_DIR=$ffmpegBuildDir"
                    )
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        buildConfig = false
    }

    if (!ffmpegSourceDir.isNullOrBlank() && !ffmpegBuildDir.isNullOrBlank()) {
        externalNativeBuild {
            cmake {
                path = file("src/main/jni/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }
}

dependencies {
    api(libs.media3.decoder)
    implementation(libs.media3.common)
    compileOnly(files("../app/libs/lib-exoplayer-release.aar"))
    implementation("androidx.annotation:annotation:1.9.1")
    compileOnly("org.checkerframework:checker-qual:3.48.4")
}
