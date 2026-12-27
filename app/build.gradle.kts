// Copyright 2026 MTs0ra, GPL-3.0-or-later
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

plugins {
    id("com.android.application")
}

android {
    namespace = "com.voicemerge.poc"
    compileSdk = 37
    // Only build-tools 36.0.0 is installed; pin it so nothing is auto-downloaded.
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.mts0ra.rnr"
        minSdk = 26
        targetSdk = 37
        // Every build: raise versionCode and change BUILD_COLOR
        versionCode = 69
        versionName = "0.59.0"
        buildConfigField("int", "BUILD_COLOR", "0xFF9FA8DA") // indigo-lilac (ARGB)
        // Local time at Gradle configuration, e.g. "2026-11-12 18:05".
        buildConfigField(
            "String",
            "BUILD_TIME",
            "\"" + LocalDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) + "\""
        )
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // Play beta: unsigned release (signed by hand outside the repo), not debuggable, no minify.
    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = false
        }
    }

    // Off by default in AGP 9; needed for BUILD_COLOR / BUILD_TIME above.
    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The Kokoro model lives in the install-time asset pack :kokoro_pack (not in the base).
    assetPacks += listOf(":kokoro_pack")

    // Keep the Kokoro model files uncompressed in the APK so the native
    // AssetManager can map them directly instead of inflating ~150 MB in RAM.
    androidResources {
        noCompress += listOf("onnx", "bin", "fst", "txt")
    }
}
