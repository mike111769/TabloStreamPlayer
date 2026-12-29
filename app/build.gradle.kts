plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.tablostream.player"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.tablostream.player.alpha"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "0.1.0-alpha.1"
        ndk {
            abiFilters += listOf("armeabi-v7a")
        }
    }
    defaultConfig {
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
            }
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".mediadev" }
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES")
    }
}

android.applicationVariants.all {
    if (buildType.name == "debug") {
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                "tablo-stream-player-alpha-debug.apk"
        }
    }
}

dependencies {
    implementation(files("libs/ffmpeg-kit-yadif-alpha.aar"))
    implementation("com.arthenica:smart-exception-java:0.2.1")
    implementation("androidx.media3:media3-exoplayer:1.7.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.7.1")
    implementation("androidx.media3:media3-ui:1.7.1")
}
