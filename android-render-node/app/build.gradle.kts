plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "studio.zypher.rendernode"
    compileSdk = 35

    defaultConfig {
        applicationId = "studio.zypher.rendernode"
        minSdk = 29
        targetSdk = 35
        versionCode = 15
        versionName = "1.0.4"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    // Keep the core runtime and GPU delegate on exactly the same ExecuTorch release.
    implementation("org.pytorch:executorch-android-vulkan:1.5.1")
}
