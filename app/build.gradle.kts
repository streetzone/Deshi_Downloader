plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// yt-dlp / ffmpeg wrapper library version. If a build ever says it cannot find this
// version, change it to a newer one from https://central.sonatype.com (search "youtubedl-android").
val ytdlVersion = "0.17.2"

android {
    namespace = "com.streetzone.deshidownloader"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.streetzone.deshidownloader"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        ndk {
            // Most phones are arm64-v8a. armeabi-v7a is for old 32-bit phones.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        // A fixed key lives in the repo so every new build can update the previous install.
        create("release") {
            storeFile = file("release.keystore")
            storePassword = "deshi123"
            keyAlias = "deshi"
            keyPassword = "deshi123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            // yt-dlp's python and ffmpeg binaries must be extracted to disk to run.
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation("io.github.junkfood02.youtubedl-android:library:$ytdlVersion")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:$ytdlVersion")
    implementation("org.nanohttpd:nanohttpd:2.3.1")
}
