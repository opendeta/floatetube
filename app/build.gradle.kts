plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.floattube.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.floattube.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 9
        versionName = "1.3.4-boom"

        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    // youtubedl-boom ships python/ffmpeg/aria2c as *.zip.so inside jniLibs and runs
    // them from the native library dir => legacy packaging is mandatory.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/*.zip.so"
        }
        resources.excludes += setOf(
            "META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/LICENSE*",
            "META-INF/version-control-info.textproto", "DebugProbesKt.bin",
            "kotlin/**", "okhttp3/internal/publicsuffix/*"
        )
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            isDebuggable = true
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { buildConfig = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Media3 playback + media session + PiP UI
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.4.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // yt-dlp on device (python + lite ffmpeg), arm64-v8a / armeabi-v7a only
    implementation("io.github.farimarwat:youtubedl-boom-lite:1.0.24")
    implementation("io.github.farimarwat:youtubedl-boom-commons:1.3")
}
